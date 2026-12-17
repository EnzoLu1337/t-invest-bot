package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.SecurityInfo

data class BondListing(val instrument: Instrument, val forIis: Boolean)

fun interface BondCatalogue {
    fun listings(): List<BondListing>
}

data class BondClose(val ticker: String, val maturity: LocalDate, val yieldPercent: BigDecimal,
    val durationDays: Int, val turnover: BigDecimal)

fun interface BondBoard {
    fun closes(board: String, date: LocalDate): List<BondClose>
}

enum class BondNeed { UNDERWEIGHT, EXCESS_CASH, REPLACEMENT }

data class BondCandidate(
    val uid: InstrumentUid, val ticker: String, val isin: String, val sector: String, val issuer: String,
    val qualifiedOnly: Boolean, val forIis: Boolean, val board: String, val maturity: LocalDate,
    val yieldPercent: BigDecimal, val durationDays: Int, val benchmark: BigDecimal, val turnover: BigDecimal,
    val rating: String?, val fitsHorizon: Boolean, val liquid: Boolean,
) {
    val government get() = board == "TQOB"
    val spread get() = yieldPercent - benchmark
    val score get() = listOf(spread.signum() > 0, fitsHorizon, liquid).count { it }
}

data class BondScreen(val week: LocalDate, val asOf: LocalDate, val need: BondNeed,
    val checked: Int, val ratingChecks: Int, val candidates: List<BondCandidate>)

interface BondScreens {
    fun find(week: LocalDate): BondScreen?
    fun save(screen: BondScreen): Boolean
}

fun interface BondDescriptions {
    fun bondInfo(ticker: String, isin: String): SecurityInfo?
}
