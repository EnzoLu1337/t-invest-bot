package ru.enzolu.invest.storage.market

import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.ShareNeed
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens

@Repository
class JdbcShareScreens(private val jdbc: JdbcClient) : ShareScreens {
    @Serializable
    private data class Candidate(
        val uid: String, val ticker: String, val isin: String, val sector: String, val issuer: String,
        val qualified: Boolean, val pe: String, val median: String, val turnover: String,
        val drawdown: String?, val reasons: Set<String>, val dividendYield: String? = null,
    )

    override fun save(screen: ShareScreen): Boolean {
        val rows = screen.candidates.map {
            Candidate(it.uid.value, it.ticker, it.isin, it.sector, it.issuer, it.qualifiedOnly, it.pe.toPlainString(),
                it.median.toPlainString(), it.turnover.toPlainString(), it.drawdown?.toPlainString(), it.reasons,
                it.dividendYield?.toPlainString())
        }
        return jdbc.sql("""
            insert into share_screen (week_start, as_of, need, members, priced, checked, candidates)
            values (:week, :date, :need, :members, :priced, :checked, cast(:rows as jsonb))
            on conflict (week_start) do nothing
        """.trimIndent()).param("week", screen.week).param("date", screen.asOf).param("need", screen.need.name)
            .param("members", screen.members).param("priced", screen.priced).param("checked", screen.checked)
            .param("rows", Json.encodeToString(rows)).update() == 1
    }

    override fun find(week: LocalDate): ShareScreen? =
        jdbc.sql("select * from share_screen where week_start = :week").param("week", week).query { rs, _ ->
            val rows = Json.decodeFromString<List<Candidate>>(rs.getString("candidates"))
            ShareScreen(week, rs.getObject("as_of", LocalDate::class.java), ShareNeed.valueOf(rs.getString("need")),
                rs.getInt("members"), rs.getInt("priced"), rs.getInt("checked"), rows.map {
                    ScreenCandidate(InstrumentUid(it.uid), it.ticker, it.isin, it.sector, it.issuer, it.qualified,
                        it.pe.toBigDecimal(), it.median.toBigDecimal(), it.turnover.toBigDecimal(),
                        it.drawdown?.toBigDecimal(), it.reasons, it.dividendYield?.toBigDecimal())
                })
        }.optional().orElse(null)
}
