package ru.enzolu.invest.storage

import java.time.LocalDate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.ResearchHistory

@Repository
class JdbcResearchHistory(private val jdbc: JdbcClient) : ResearchHistory {
    override fun latest(uids: Set<InstrumentUid>, through: LocalDate): Map<InstrumentUid, LocalDate> {
        if (uids.isEmpty()) return emptyMap()
        return jdbc.sql("""
            select h.instrument_uid, max(r.run_date) as reviewed
            from digest_headline_review h join digest_run r on r.id = h.run_id
            where r.role = 'OFFICIAL' and r.status = 'SENT' and r.run_date <= :through
              and h.instrument_uid in (:uids)
            group by h.instrument_uid
        """.trimIndent()).param("through", through).param("uids", uids.map { it.value }).query { row, _ ->
            InstrumentUid(row.getString("instrument_uid")) to row.getObject("reviewed", LocalDate::class.java)
        }.list().toMap()
    }
}
