package ru.enzolu.invest.storage.market

import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.BondNeed
import ru.enzolu.invest.domain.port.BondScreen
import ru.enzolu.invest.domain.port.BondScreens

@Repository
class JdbcBondScreens(private val jdbc: JdbcClient) : BondScreens {
    @Serializable
    private data class Candidate(
        val uid: String, val ticker: String, val isin: String, val sector: String, val issuer: String,
        val qualified: Boolean, val forIis: Boolean, val board: String, val maturity: String,
        val yieldPercent: String, val days: Int, val benchmark: String, val turnover: String,
        val rating: String?, val fits: Boolean, val liquid: Boolean,
    )

    override fun save(screen: BondScreen): Boolean {
        val rows = screen.candidates.map {
            Candidate(it.uid.value, it.ticker, it.isin, it.sector, it.issuer, it.qualifiedOnly, it.forIis, it.board,
                it.maturity.toString(), it.yieldPercent.toPlainString(), it.durationDays, it.benchmark.toPlainString(),
                it.turnover.toPlainString(), it.rating, it.fitsHorizon, it.liquid)
        }
        return jdbc.sql("""
            insert into bond_screen (week_start, as_of, need, checked, rating_checks, candidates)
            values (:week, :date, :need, :checked, :ratings, cast(:rows as jsonb))
            on conflict (week_start) do nothing
        """.trimIndent()).param("week", screen.week).param("date", screen.asOf).param("need", screen.need.name)
            .param("checked", screen.checked).param("ratings", screen.ratingChecks)
            .param("rows", Json.encodeToString(rows)).update() == 1
    }

    override fun find(week: LocalDate): BondScreen? =
        jdbc.sql("select * from bond_screen where week_start = :week").param("week", week).query { rs, _ ->
            val rows = Json.decodeFromString<List<Candidate>>(rs.getString("candidates"))
            BondScreen(week, rs.getObject("as_of", LocalDate::class.java), BondNeed.valueOf(rs.getString("need")),
                rs.getInt("checked"), rs.getInt("rating_checks"), rows.map {
                    BondCandidate(InstrumentUid(it.uid), it.ticker, it.isin, it.sector, it.issuer, it.qualified,
                        it.forIis, it.board, LocalDate.parse(it.maturity), it.yieldPercent.toBigDecimal(), it.days,
                        it.benchmark.toBigDecimal(), it.turnover.toBigDecimal(), it.rating, it.fits, it.liquid)
                })
        }.optional().orElse(null)
}
