package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid

/** fee is a positive broker fixed_commission value, comparable only within this field. */
data class FundListing(
    val uid: InstrumentUid, val ticker: String, val isin: String, val name: String,
    val sector: String?, val focus: String?, val qualifiedOnly: Boolean, val forIis: Boolean, val fee: BigDecimal?,
)

fun interface FundCatalogue {
    fun funds(): List<FundListing>
}

enum class FundNeed { UNDERWEIGHT, EXCESS_CASH }

data class FundCandidate(val listing: FundListing, val turnover: BigDecimal, val liquid: Boolean, val lowerFee: Boolean) {
    // All candidates fill a gap in the standalone FUNDS allocation.
    val score get() = 1 + listOf(liquid, lowerFee).count { it }
}

data class FundScreen(val week: LocalDate, val asOf: LocalDate, val need: FundNeed, val members: Int,
    val checked: Int, val medianFee: BigDecimal?, val candidates: List<FundCandidate>)

interface FundScreens {
    fun find(week: LocalDate): FundScreen?
    fun save(screen: FundScreen): Boolean
}
