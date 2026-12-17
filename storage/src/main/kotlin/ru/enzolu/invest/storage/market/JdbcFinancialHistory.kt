package ru.enzolu.invest.storage.market

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import java.time.temporal.ChronoUnit.MICROS
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FinancialObservations
import ru.enzolu.invest.domain.port.FinancialReading
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.Issuer

@Repository
class JdbcFinancialHistory(private val jdbc: JdbcClient) : FinancialObservations {
    @Serializable
    private data class Row(val value: String, val prior: String?)

    override fun append(observation: FinancialObservation): Boolean {
        val figures = observation.figures.mapKeys { it.key.name }.mapValues { (_, reading) ->
            Row(reading.value.toPlainString(), reading.prior?.toPlainString())
        }
        return jdbc.sql("""
            insert into financial_observation (issuer, week_start, checked_at, period_end, figures)
            values (:issuer, :week, :at, :period, cast(:figures as jsonb))
            on conflict (issuer, week_start) do nothing
        """.trimIndent()).param("issuer", observation.issuer.name).param("week", observation.week)
            .param("at", observation.checkedAt.truncatedTo(MICROS).atOffset(UTC))
            .param("period", observation.period).param("figures", Json.encodeToString(figures)).update() == 1
    }

    override fun recent(at: Instant): Map<Issuer, List<FinancialObservation>> = jdbc.sql("""
        select * from (
            select issuer, checked_at, period_end, figures,
                   row_number() over (partition by issuer order by week_start desc) as position
            from financial_observation where checked_at <= :at
        ) ranked where position <= 2 order by issuer, position
    """.trimIndent()).param("at", at.truncatedTo(MICROS).atOffset(UTC))
        .query { rs, _ ->
            val rows = Json.decodeFromString<Map<String, Row>>(rs.getString("figures"))
            FinancialObservation(Issuer.valueOf(rs.getString("issuer")),
                rs.getObject("checked_at", OffsetDateTime::class.java).toInstant(),
                rs.getObject("period_end", LocalDate::class.java),
                rows.mapKeys { Indicator.valueOf(it.key) }.mapValues { (_, row) ->
                    FinancialReading(row.value.toBigDecimal(), row.prior?.toBigDecimal())
                })
        }.list().groupBy { it.issuer }
}
