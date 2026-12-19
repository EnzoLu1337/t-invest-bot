package ru.enzolu.invest.storage

import java.sql.Types
import java.time.LocalDate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.storage.json.DigestArchiveJson

@Repository
class JdbcObservationHistory(private val jdbc: JdbcClient) : ObservationHistory {
    override fun find(number: Int, date: LocalDate?): DigestObservation? {
        if (number !in 1..6) return null
        if (number >= 4) return jdbc.sql("""
            with issue as (
                select id, run_date, archive from digest_run
                where role = 'OFFICIAL' and status = 'SENT'
                  and (cast(:day as date) is null or run_date = :day)
                order by run_date desc limit 1
            )
            select i.run_date, i.archive, d.* from issue i join digest_recommendation d on i.id = d.run_id
            where d.blocks = '[]'::jsonb and d.trade_terms ->> 'ordinal' = :number
        """.trimIndent()).param("day", date, Types.DATE).param("number", number.toString()).query { row, _ ->
            DigestArchiveJson.trade(row.getString("archive"), row.getObject("run_date", LocalDate::class.java),
                readRecommendation(row))
        }.list().singleOrNull()
        // Legacy archives have run-local refs only. Never infer identity from their tickers.
        return jdbc.sql("""
            with issue as (
                select id, run_date, archive from digest_run
                where role = 'OFFICIAL' and status = 'SENT'
                  and (cast(:day as date) is null or run_date = :day)
                order by run_date desc limit 1
            )
            select i.run_date, i.archive, (
                select max(r.run_date) from digest_observation h join digest_run r on r.id = h.run_id
                where h.instrument_uid = o.instrument_uid and r.run_date < i.run_date
                  and r.role = 'OFFICIAL' and r.status = 'SENT'
            ) as previous_date
            from issue i left join digest_observation o on o.run_id = i.id and o.ordinal = :number
        """.trimIndent()).param("day", date, Types.DATE).param("number", number).query { row, _ ->
            DigestArchiveJson.observation(row.getString("archive"), number, row.getObject("run_date", LocalDate::class.java),
                row.getObject("previous_date", LocalDate::class.java))
        }.list().singleOrNull()
    }
}
