package ru.enzolu.invest.storage.market

import java.sql.Timestamp
import java.time.LocalDate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.CandidateKind
import ru.enzolu.invest.domain.port.CandidateLifecycle
import ru.enzolu.invest.domain.port.CandidateLifecycleEntry
import ru.enzolu.invest.domain.port.CandidateTransition

@Repository
class JdbcCandidateLifecycle(private val jdbc: JdbcClient) : CandidateLifecycle {
    override fun save(entry: CandidateLifecycleEntry): Boolean = jdbc.sql("""
        insert into candidate_lifecycle (week_start, instrument_uid, kind, score, status, reason, observed_at, fingerprint)
        values (:week, :uid, :kind, :score, :status, :reason, :observed, :fingerprint)
        on conflict (week_start, instrument_uid, kind) do nothing
    """.trimIndent())
        .param("week", entry.week).param("uid", entry.uid.value).param("kind", entry.kind.name)
        .param("score", entry.score).param("status", entry.status.name).param("reason", entry.reason)
        .param("observed", Timestamp.from(entry.observedAt)).param("fingerprint", entry.fingerprint).update() == 1

    override fun find(week: LocalDate): List<CandidateLifecycleEntry> = jdbc.sql("""
        select week_start, instrument_uid, kind, score, status, reason, observed_at, fingerprint
        from candidate_lifecycle where week_start = :week
        order by kind, score desc, instrument_uid
    """.trimIndent()).param("week", week).query { rs, _ -> rs.toEntry() }.list()

    private fun java.sql.ResultSet.toEntry() = CandidateLifecycleEntry(
        getObject("week_start", LocalDate::class.java), InstrumentUid(getString("instrument_uid")),
        CandidateKind.valueOf(getString("kind")), getInt("score"),
        CandidateTransition.valueOf(getString("status")), getString("reason"), getTimestamp("observed_at").toInstant(),
        getString("fingerprint"),
    )
}
