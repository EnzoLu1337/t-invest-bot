package ru.enzolu.invest.storage.market

import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import java.time.temporal.ChronoUnit.MICROS
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.storage.json.CorporateRowsJson

@Repository
class JdbcCorporateEventsRepository(private val jdbc: JdbcClient) : CorporateEventsRepository {
    @Transactional
    override fun append(check: CorporateCheck) {
        val rows = check.rows?.let(CorporateRowsJson::encode)
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(:key, 6))")
            .param("key", "${check.key.kind.name}:${check.key.uid.value}")
            .query { _, _ -> Unit }.single()

        val identical = jdbc.sql("""
            select completed_at = :completed and from_date = :from and through_date = :through
                and failure is not distinct from :failure and rows_json is not distinct from cast(:rows as jsonb)
            from corporate_check c left join corporate_batch b on b.id = c.batch_id
            where uid = :uid and kind = :kind and attempted_at = :attempted
        """.trimIndent()).key(check.key)
            .param("attempted", check.attemptedAt.databaseTime()).param("completed", check.completedAt.databaseTime())
            .param("from", check.window.from).param("through", check.window.through)
            .param("failure", check.failure?.name, Types.VARCHAR).param("rows", rows, Types.VARCHAR)
            .query { rs, _ -> rs.getBoolean(1) }.optional().orElse(null)
        if (identical != null) {
            require(identical) { "Conflicting corporate check replay" }
            return
        }

        val batchId = rows?.let { matchingBatch(check.key, it) ?: insertBatch(it) }
        jdbc.sql("""
            insert into corporate_check (uid, kind, attempted_at, completed_at, from_date, through_date, batch_id, failure)
            values (:uid, :kind, :attempted, :completed, :from, :through, :batch, :failure)
        """.trimIndent()).key(check.key)
            .param("attempted", check.attemptedAt.databaseTime()).param("completed", check.completedAt.databaseTime())
            .param("from", check.window.from).param("through", check.window.through)
            .param("batch", batchId, Types.BIGINT).param("failure", check.failure?.name, Types.VARCHAR).update()
    }

    override fun history(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>> {
        if (keys.isEmpty()) return emptyMap()
        return jdbc.sql("""
            select c.*, b.rows_json from corporate_check c left join corporate_batch b on b.id = c.batch_id
            where completed_at <= :asOf and uid in (:uids)
            order by completed_at, c.id
        """.trimIndent()).param("asOf", asOf.databaseTime()).param("uids", keys.map { it.uid.value }.toSet())
            .query { rs, _ ->
                val key = CorporateKey(InstrumentUid(rs.getString("uid")), CorporateKind.valueOf(rs.getString("kind")))
                if (key in keys) rs.toCheck(key) else null
            }.list().filterNotNull().groupBy { it.key }
    }

    override fun pending(asOf: Instant): Map<InstrumentUid, LocalDate> {
        val day = asOf.moscowDate()
        val earliestPayment = day.minusDays(30)
        val earliestRecord = day.minusDays(365)
        return jdbc.sql("""
            select distinct on (uid) uid, b.rows_json
            from corporate_check c join corporate_batch b on b.id = c.batch_id
            where kind = 'DIVIDEND' and completed_at <= :asOf
            order by uid, completed_at desc, c.id desc
        """.trimIndent()).param("asOf", asOf.databaseTime())
            .query { rs, _ ->
                val earliest = CorporateRowsJson.decodeDividends(rs.getString("rows_json")).asSequence()
                    .filter { it.type != "Cancelled" && it.day >= earliestRecord }
                    .filter { row -> row.payment?.atOffset(UTC)?.toLocalDate()?.let { it >= earliestPayment } == true }
                    .minOfOrNull { it.day }
                earliest?.let { InstrumentUid(rs.getString("uid")) to it }
            }.list().filterNotNull().toMap()
    }

    private fun matchingBatch(key: CorporateKey, rows: String): Long? = jdbc.sql("""
        select b.id from (
            select batch_id from corporate_check
            where uid = :uid and kind = :kind and batch_id is not null
            order by completed_at desc, id desc limit 1
        ) latest join corporate_batch b on b.id = latest.batch_id
        where b.rows_json = cast(:rows as jsonb)
    """.trimIndent()).key(key).param("rows", rows).query { rs, _ -> rs.getLong(1) }.optional().orElse(null)

    private fun insertBatch(rows: String): Long = jdbc.sql("""
        insert into corporate_batch (rows_json) values (cast(:rows as jsonb)) returning id
    """.trimIndent()).param("rows", rows).query { rs, _ -> rs.getLong(1) }.single()

    private fun JdbcClient.StatementSpec.key(key: CorporateKey) = param("uid", key.uid.value).param("kind", key.kind.name)

    private fun Instant.databaseTime(): OffsetDateTime = truncatedTo(MICROS).atOffset(UTC)

    private fun ResultSet.toCheck(key: CorporateKey) = CorporateCheck(
        key,
        EventWindow(getObject("from_date", LocalDate::class.java), getObject("through_date", LocalDate::class.java)),
        getObject("attempted_at", OffsetDateTime::class.java).toInstant(),
        getObject("completed_at", OffsetDateTime::class.java).toInstant(),
        getString("rows_json")?.let { CorporateRowsJson.decode(key.kind, it) },
        getString("failure")?.let(CorporateFailure::valueOf),
        getLong("id"),
    )
}
