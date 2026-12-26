package ru.enzolu.invest.storage.digest

import java.sql.Connection
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.datasource.SingleConnectionDataSource
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.support.JdbcTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import ru.enzolu.invest.domain.digest.DeliveryFailure
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestPart
import ru.enzolu.invest.domain.digest.DigestRun
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRunStatus
import ru.enzolu.invest.domain.digest.PartStatus
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.LockedDigestDate
import ru.enzolu.invest.domain.port.StoredReview
import ru.enzolu.invest.storage.json.DigestArchiveJson
import ru.enzolu.invest.storage.stageRecommendations

class JdbcDigestRunStore(
    private val dataSource: DataSource,
    private val openSession: () -> Connection,
) : DigestRunStore {
    override fun recoveryDates(): List<LocalDate> = JdbcClient.create(dataSource)
        .sql("select distinct run_date from digest_run where status in ('RUNNING','RENDERED') order by run_date")
        .query(RowMapper { rs, _ -> rs.getObject("run_date", LocalDate::class.java) })
        .list()

    override fun reviewReport(runId: Long): StoredReview? = JdbcClient.create(dataSource)
        .sql("select archive from digest_run where id = :id and role = 'REVIEW' and status = 'SENT' and archive is not null")
        .param("id", runId).query(String::class.java).optional()
        .map(DigestArchiveJson::storedReview).orElse(null)

    override fun latestReviewReport(): StoredReview? = JdbcClient.create(dataSource)
        .sql("select archive from digest_run where role = 'REVIEW' and status = 'SENT' and archive is not null order by id desc limit 1")
        .query(String::class.java).optional()
        .map(DigestArchiveJson::storedReview).orElse(null)

    override fun <T : Any> tryWithDate(date: LocalDate, block: (LockedDigestDate) -> T): T? = openSession().use { session ->
        val sessionDataSource = SingleConnectionDataSource(session, true)
        val jdbc = JdbcClient.create(sessionDataSource)
        val locked = jdbc.sql("select pg_try_advisory_lock(:namespace, :day)")
            .param("namespace", LOCK_NAMESPACE)
            .param("day", Math.toIntExact(date.toEpochDay()))
            .query(Boolean::class.java)
            .single()
        if (!locked) null else {
            val transactions = TransactionTemplate(JdbcTransactionManager(sessionDataSource))
            block(JdbcLockedDigestDate(date, jdbc, transactions))
        }
    }

    private class JdbcLockedDigestDate(
        private val date: LocalDate,
        private val jdbc: JdbcClient,
        private val transactions: TransactionTemplate,
    ) : LockedDigestDate {
        override fun runs(): List<DigestRun> = jdbc.sql(
            "select * from digest_run where run_date = :date order by id",
        ).param("date", date).query(RUN).list()

        override fun parts(runId: Long): List<DigestPart> = jdbc.sql(
            """select p.* from digest_message_part p join digest_run r on r.id = p.run_id
                where p.run_id = :id and r.run_date = :date order by p.ordinal""",
        ).param("id", runId).param("date", date).query(PART).list()

        override fun researchReplay(): ru.enzolu.invest.domain.digest.ResearchReplay? = jdbc.sql(
            """select archive from digest_run
                where run_date = :date and role = 'PREVIEW' and status = 'SENT' and archive is not null
                  and jsonb_typeof(archive -> 'researchReplay') = 'object'
                order by id desc limit 1""".trimIndent(),
        ).param("date", date).query(String::class.java).optional()
            .map(DigestArchiveJson::researchReplay).orElse(null)

        override fun claimManualRequest(key: String): Boolean = tx {
            jdbc.sql("insert into digest_manual_request(request_key, run_date) values (:key, :date) on conflict (request_key) do nothing")
                .param("key", key).param("date", date).update() == 1
        }

        override fun start(kind: DigestRunKind, role: DigestRole, now: Instant, destination: String): DigestRun = tx {
            val id = jdbc.sql(
                """insert into digest_run(run_date, kind, role, status, started_at, destination)
                    values (:date, :kind, :role, 'RUNNING', :now, :destination) returning id""",
            )
                .param("date", date).param("kind", kind.name).param("role", role.name)
                .param("now", now.utc()).param("destination", destination)
                .query(Long::class.java).single()
            jdbc.sql("select * from digest_run where id = :id and run_date = :date")
                .param("id", id).param("date", date).query(RUN).single()
        }

        override fun rendered(runId: Long, archive: DigestArchive, parts: List<String>) {
            require(parts.isNotEmpty()) { "Rendered digest must have at least one part" }
            require(parts.all { it.length in 1..4096 }) { "Digest parts must contain 1..4096 UTF-16 code units" }
            val json = DigestArchiveJson.encode(archive)
            tx {
                requireUpdated(
                    jdbc.sql("update digest_run set status = 'RENDERED', archive = cast(:archive as jsonb) where id = :id and run_date = :date and status = 'RUNNING'")
                        .param("archive", json).param("id", runId).param("date", date).update(),
                    "render run",
                )
                stageRecommendations(jdbc, runId, archive)
                val observations = (archive.commentary as? ru.enzolu.invest.domain.digest.Commentary.Valid)?.value?.watch.orEmpty()
                observations.forEachIndexed { index, entry ->
                    val uid = archive.instrumentUids[entry.instrumentRef] ?: return@forEachIndexed
                    jdbc.sql("""
                        insert into digest_observation (run_id, ordinal, instrument_uid)
                        select id, :ordinal, :uid from digest_run where id = :id and role = 'OFFICIAL'
                    """.trimIndent()).param("ordinal", index + 1).param("uid", uid.value).param("id", runId).update()
                }
                archive.reviewed.forEach { uid ->
                    jdbc.sql("""
                        insert into digest_headline_review (run_id, instrument_uid)
                        select id, :uid from digest_run where id = :id and role = 'OFFICIAL'
                    """.trimIndent()).param("id", runId).param("uid", uid.value).update()
                }
                parts.forEachIndexed { index, html ->
                    jdbc.sql(
                        "insert into digest_message_part(run_id, ordinal, html, status) values (:id, :ordinal, :html, 'PENDING')",
                    ).param("id", runId).param("ordinal", index + 1).param("html", html).update()
                }
            }
        }

        override fun publishReview(runId: Long, archive: DigestArchive, finishedAt: Instant) {
            val json = DigestArchiveJson.encode(archive)
            tx {
                requireUpdated(
                    jdbc.sql("update digest_run set status = 'SENT', archive = cast(:archive as jsonb), finished_at = :finished where id = :id and run_date = :date and role = 'REVIEW' and status = 'RUNNING'")
                        .param("archive", json).param("id", runId).param("date", date)
                        .param("finished", finishedAt.utc()).update(),
                    "publish review",
                )
                stageRecommendations(jdbc, runId, archive)
            }
        }

        override fun failBeforeRender(runId: Long, now: Instant) = tx {
            requireUpdated(
                jdbc.sql("update digest_run set status = 'FAILED', finished_at = :now where id = :id and run_date = :date and status = 'RUNNING' and archive is null and not exists (select 1 from digest_message_part p where p.run_id = digest_run.id)")
                    .param("now", now.utc()).param("id", runId).param("date", date).update(),
                "fail pre-render run",
            )
        }

        override fun beginPart(runId: Long, ordinal: Int, now: Instant) = tx {
            requireUpdated(
                jdbc.sql(
                    """update digest_run set first_attempt_at = coalesce(first_attempt_at, :now)
                        where id = :id and run_date = :date and status = 'RENDERED' and exists (
                            select 1 from digest_message_part p where p.run_id = digest_run.id and p.ordinal = :ordinal
                              and p.status = 'PENDING' and (p.not_before is null or p.not_before <= :now)
                              and not exists (select 1 from digest_message_part prior where prior.run_id = p.run_id
                                    and prior.ordinal < p.ordinal and prior.status <> 'SENT')
                        )""",
                ).param("now", now.utc()).param("id", runId).param("date", date).param("ordinal", ordinal).update(),
                "begin part parent",
            )
            requireUpdated(
                jdbc.sql(
                    """update digest_message_part p set status = 'IN_FLIGHT', not_before = null
                        from digest_run r where p.run_id = r.id and r.run_date = :date and p.run_id = :id
                          and p.ordinal = :ordinal and p.status = 'PENDING'
                          and r.status = 'RENDERED' and (p.not_before is null or p.not_before <= :now)
                          and not exists (select 1 from digest_message_part prior where prior.run_id = p.run_id
                                and prior.ordinal < p.ordinal and prior.status <> 'SENT')""",
                ).param("id", runId).param("date", date).param("ordinal", ordinal).param("now", now.utc()).update(),
                "begin part",
            )
        }

        override fun confirmPart(runId: Long, ordinal: Int, messageId: Long, now: Instant) {
            require(messageId > 0) { "Message ID must be positive" }
            tx {
                requireUpdated(
                    jdbc.sql(
                        """update digest_message_part p set status = 'SENT', message_id = :messageId
                            from digest_run r where p.run_id = r.id and p.run_id = :id and r.run_date = :date
                              and r.status = 'RENDERED' and p.ordinal = :ordinal and p.status = 'IN_FLIGHT'""",
                    ).param("messageId", messageId).param("id", runId).param("date", date).param("ordinal", ordinal).update(),
                    "confirm part",
                )
                val remaining = jdbc.sql(
                    "select count(*) from digest_message_part p join digest_run r on r.id = p.run_id where p.run_id = :id and r.run_date = :date and p.status <> 'SENT'",
                ).param("id", runId).param("date", date).query(Long::class.java).single()
                if (remaining == 0L) requireUpdated(
                    jdbc.sql("update digest_run set status = 'SENT', finished_at = :now where id = :id and run_date = :date and status = 'RENDERED'")
                        .param("now", now.utc()).param("id", runId).param("date", date).update(),
                    "finish sent run",
                )
                if (remaining == 0L) publishTheses(jdbc, runId)
            }
        }

        override fun deferPart(runId: Long, ordinal: Int, notBefore: Instant) = tx {
            requireUpdated(
                jdbc.sql(
                    """update digest_message_part p set status = 'PENDING', not_before = :notBefore
                        from digest_run r where p.run_id = r.id and r.run_date = :date and p.run_id = :id
                          and r.status = 'RENDERED' and p.ordinal = :ordinal and p.status = 'IN_FLIGHT'""",
                ).param("notBefore", notBefore.utc()).param("id", runId).param("date", date).param("ordinal", ordinal).update(),
                "defer part",
            )
        }

        override fun unknownPart(runId: Long, ordinal: Int, now: Instant) = tx {
            requireUpdated(
                jdbc.sql(
                    """update digest_message_part p set status = 'UNKNOWN'
                        from digest_run r where p.run_id = r.id and r.run_date = :date and p.run_id = :id
                          and r.status = 'RENDERED' and p.ordinal = :ordinal and p.status = 'IN_FLIGHT'""",
                ).param("id", runId).param("date", date).param("ordinal", ordinal).update(),
                "mark unknown part",
            )
            requireUpdated(
                jdbc.sql("update digest_run set status = 'DELIVERY_UNKNOWN', finished_at = :now where id = :id and run_date = :date and status = 'RENDERED'")
                    .param("now", now.utc()).param("id", runId).param("date", date).update(),
                "mark unknown run",
            )
        }

        override fun failDelivery(runId: Long, ordinal: Int, reason: DeliveryFailure, now: Instant) = tx {
            requireUpdated(
                jdbc.sql(
                    """update digest_message_part p set status = 'FAILED', not_before = null
                        from digest_run r where p.run_id = r.id and r.run_date = :date and p.run_id = :id
                          and r.status = 'RENDERED' and p.ordinal = :ordinal and p.status in ('PENDING','IN_FLIGHT')
                          and not exists (select 1 from digest_message_part prior where prior.run_id = p.run_id
                                and prior.ordinal < p.ordinal and prior.status <> 'SENT')""",
                ).param("id", runId).param("date", date).param("ordinal", ordinal).update(),
                "fail delivery part",
            )
            requireUpdated(
                jdbc.sql("update digest_run set status = 'DELIVERY_FAILED', delivery_failure = :reason, finished_at = :now where id = :id and run_date = :date and status = 'RENDERED'")
                    .param("reason", reason.name).param("now", now.utc()).param("id", runId).param("date", date).update(),
                "fail delivery run",
            )
        }

        private fun <T> tx(block: () -> T): T = requireNotNull(transactions.execute { block() })

        /** Publish theses only after the final Telegram part has been confirmed SENT. */
        private fun publishTheses(jdbc: JdbcClient, runId: Long) {
            jdbc.sql("""
                select instrument_uid, stance, business_view, valuation_view, horizon_days, evidence
                from digest_recommendation
                where run_id = :run and blocks = '[]'::jsonb and action <> 'CANCEL'
                order by instrument_uid
            """.trimIndent()).param("run", runId).query { rs, _ ->
                val uid = rs.getString("instrument_uid")
                jdbc.sql("update thesis set status = 'RETIRED', change_reason = 'superseded by official digest' where instrument_uid = :uid and status = 'ACTIVE'")
                    .param("uid", uid).update()
                jdbc.sql("""
                    insert into thesis(instrument_uid, version, status, stance, business_view, valuation_view,
                        arguments_for, arguments_against, risks, horizon_days, review_by, evidence,
                        change_reason, created_run_id, last_confirmed_run_id)
                    select :uid, coalesce((select max(version) from thesis where instrument_uid = :uid), 0) + 1,
                        'ACTIVE', :stance, :business, :valuation,
                        '[]'::jsonb, '[]'::jsonb, '[]'::jsonb, :horizon,
                        r.run_date + least(greatest(:horizon / 4, 1), 90) * interval '1 day',
                        cast(:evidence as jsonb), 'official digest', r.id, r.id
                    from digest_run r
                    where r.id = :run
                """.trimIndent()).param("uid", uid).param("stance", rs.getString("stance"))
                    .param("business", rs.getString("business_view"))
                    .param("valuation", rs.getString("valuation_view"), java.sql.Types.VARCHAR)
                    .param("horizon", rs.getInt("horizon_days"))
                    .param("evidence", rs.getString("evidence")).param("run", runId).update()
                Unit
            }.list()
        }
    }

    private companion object {
        const val LOCK_NAMESPACE = 0x494E5644

        fun Instant.utc() = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)

        fun requireUpdated(count: Int, operation: String) {
            check(count == 1) { "Expected one row for $operation, updated $count" }
        }

        val RUN = RowMapper { rs, _ ->
            DigestRun(
                id = rs.getLong("id"), date = rs.getObject("run_date", LocalDate::class.java),
                kind = DigestRunKind.valueOf(rs.getString("kind")), role = DigestRole.valueOf(rs.getString("role")),
                status = DigestRunStatus.valueOf(rs.getString("status")),
                startedAt = rs.getObject("started_at", OffsetDateTime::class.java).toInstant(),
                firstAttemptAt = rs.getObject("first_attempt_at", OffsetDateTime::class.java)?.toInstant(),
                destination = rs.getString("destination"),
                failure = rs.getString("delivery_failure")?.let(DeliveryFailure::valueOf),
            )
        }

        val PART = RowMapper { rs, _ ->
            DigestPart(
                ordinal = rs.getInt("ordinal"), html = rs.getString("html"), status = PartStatus.valueOf(rs.getString("status")),
                messageId = rs.getObject("message_id", Long::class.javaObjectType),
                notBefore = rs.getObject("not_before", OffsetDateTime::class.java)?.toInstant(),
            )
        }
    }
}
