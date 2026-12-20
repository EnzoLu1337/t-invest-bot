package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid

fun interface BroadMarketIndex {
    fun constituents(date: LocalDate): Set<String>
}

fun interface ShareMetrics {
    fun screen(tickers: Set<String>): List<ShareMetric>
}

/** ROE and yield are native broker values for same-field ranking only. */
data class ShareMetric(
    val uid: InstrumentUid, val ticker: String, val isin: String, val sector: String, val qualifiedOnly: Boolean,
    val pe: BigDecimal, val roe: BigDecimal?, val dividendYield: BigDecimal?, val netDebtToEbitda: BigDecimal?,
)

enum class ShareNeed { UNDERWEIGHT, EXCESS_CASH }

data class ScreenCandidate(
    val uid: InstrumentUid, val ticker: String, val isin: String, val sector: String, val issuer: String,
    val qualifiedOnly: Boolean, val pe: BigDecimal, val median: BigDecimal, val turnover: BigDecimal,
    val drawdown: BigDecimal?, val reasons: Set<String>, val dividendYield: BigDecimal? = null,
)

data class ShareScreen(
    val week: LocalDate, val asOf: LocalDate, val need: ShareNeed, val members: Int, val priced: Int,
    val checked: Int, val candidates: List<ScreenCandidate>,
)

interface ShareScreens {
    fun find(week: LocalDate): ShareScreen?
    fun save(screen: ShareScreen): Boolean
}
