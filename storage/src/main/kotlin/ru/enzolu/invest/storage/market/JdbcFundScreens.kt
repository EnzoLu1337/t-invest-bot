package ru.enzolu.invest.storage.market

import java.sql.Types
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.domain.port.FundListing
import ru.enzolu.invest.domain.port.FundNeed
import ru.enzolu.invest.domain.port.FundScreen
import ru.enzolu.invest.domain.port.FundScreens

@Repository
class JdbcFundScreens(private val jdbc: JdbcClient) : FundScreens {
    @Serializable
    private data class Candidate(
        val uid: String, val ticker: String, val isin: String, val name: String, val sector: String?, val focus: String?,
        val qualified: Boolean, val forIis: Boolean, val fee: String?, val turnover: String,
        val liquid: Boolean, val lowerFee: Boolean,
    )

    override fun save(screen: FundScreen): Boolean {
        val rows = screen.candidates.map { item ->
            with(item.listing) {
                Candidate(uid.value, ticker, isin, name, sector, focus, qualifiedOnly, forIis, fee?.toPlainString(),
                    item.turnover.toPlainString(), item.liquid, item.lowerFee)
            }
        }
        return jdbc.sql("""
            insert into fund_screen (week_start, as_of, need, members, checked, median_fee, candidates)
            values (:week, :date, :need, :members, :checked, :median, cast(:rows as jsonb))
            on conflict (week_start) do nothing
        """.trimIndent()).param("week", screen.week).param("date", screen.asOf).param("need", screen.need.name)
            .param("members", screen.members).param("checked", screen.checked)
            .param("median", screen.medianFee, Types.NUMERIC).param("rows", Json.encodeToString(rows)).update() == 1
    }

    override fun find(week: LocalDate): FundScreen? =
        jdbc.sql("select * from fund_screen where week_start = :week").param("week", week).query { rs, _ ->
            val rows = Json.decodeFromString<List<Candidate>>(rs.getString("candidates"))
            FundScreen(week, rs.getObject("as_of", LocalDate::class.java), FundNeed.valueOf(rs.getString("need")),
                rs.getInt("members"), rs.getInt("checked"), rs.getBigDecimal("median_fee"), rows.map {
                    val listing = FundListing(InstrumentUid(it.uid), it.ticker, it.isin, it.name, it.sector, it.focus,
                        it.qualified, it.forIis, it.fee?.toBigDecimal())
                    FundCandidate(listing, it.turnover.toBigDecimal(), it.liquid, it.lowerFee)
                })
        }.optional().orElse(null)
}
