package ru.enzolu.invest.storage

import java.sql.Types
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.ThesisRecord
import ru.enzolu.invest.domain.port.ThesisStatus
import ru.enzolu.invest.domain.port.ThesisStore

@Repository
class JdbcThesisStore(private val jdbc: JdbcClient) : ThesisStore {
    override fun active(uid: InstrumentUid): ThesisRecord? = jdbc.sql("""
        select * from thesis where instrument_uid = :uid and status = 'ACTIVE'
        order by version desc limit 1
    """.trimIndent()).param("uid", uid.value).query { rs, _ -> rs.toRecord() }.optional().orElse(null)

    @Transactional
    override fun save(record: ThesisRecord): ThesisRecord {
        if (record.status == ThesisStatus.ACTIVE) {
            jdbc.sql("update thesis set status = 'RETIRED', change_reason = :reason where instrument_uid = :uid and status = 'ACTIVE'")
                .param("uid", record.instrumentUid.value).param("reason", record.changeReason, Types.VARCHAR).update()
        }
        val id = jdbc.sql("""
            insert into thesis(instrument_uid, version, status, stance, business_view, valuation_view,
                arguments_for, arguments_against, risks, horizon_days, review_by, evidence, change_reason,
                created_run_id, last_confirmed_run_id, created_at)
            values (:uid, :version, :status, :stance, :business, :valuation, cast(:for as jsonb),
                cast(:against as jsonb), cast(:risks as jsonb), :horizon, :review, cast(:evidence as jsonb),
                :reason, :created, :confirmed, coalesce(:createdAt, now()))
            returning id
        """.trimIndent()).param("uid", record.instrumentUid.value).param("version", record.version)
            .param("status", record.status.name).param("stance", record.stance.name)
            .param("business", record.businessView).param("valuation", record.valuationView, Types.VARCHAR)
            .param("for", record.argumentsFor).param("against", record.argumentsAgainst).param("risks", record.risks)
            .param("horizon", record.horizonDays).param("review", record.reviewBy).param("evidence", record.evidence)
            .param("reason", record.changeReason, Types.VARCHAR).param("created", record.createdRunId, Types.BIGINT)
            .param("confirmed", record.lastConfirmedRunId, Types.BIGINT)
            .param("createdAt", record.createdAt?.atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
            .query(Long::class.java).single()
        return record.copy(id = id)
    }

    @Transactional
    override fun retire(uid: InstrumentUid, reason: String, runId: Long?): Boolean = jdbc.sql("""
        update thesis set status = 'RETIRED', change_reason = :reason, last_confirmed_run_id = :run
        where instrument_uid = :uid and status = 'ACTIVE'
    """.trimIndent()).param("uid", uid.value).param("reason", reason)
        .param("run", runId, Types.BIGINT).update() == 1

    private fun java.sql.ResultSet.toRecord() = ThesisRecord(
        id = getLong("id"), instrumentUid = InstrumentUid(getString("instrument_uid")),
        version = getInt("version"), status = ThesisStatus.valueOf(getString("status")),
        stance = Stance.valueOf(getString("stance")), businessView = getString("business_view"),
        valuationView = getString("valuation_view"), argumentsFor = getString("arguments_for"),
        argumentsAgainst = getString("arguments_against"), risks = getString("risks"),
        horizonDays = getInt("horizon_days"), reviewBy = getObject("review_by", java.time.LocalDate::class.java),
        evidence = getString("evidence"), changeReason = getString("change_reason"),
        createdRunId = getObject("created_run_id") as Long?, lastConfirmedRunId = getObject("last_confirmed_run_id") as Long?,
        createdAt = getObject("created_at", OffsetDateTime::class.java)?.toInstant(),
    )
}
