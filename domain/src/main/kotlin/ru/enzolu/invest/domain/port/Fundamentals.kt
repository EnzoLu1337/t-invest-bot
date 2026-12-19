package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money

enum class Ttm { REVENUE, PROFIT, EBITDA, FCF }

/** Rolling broker figures, independent of the issuer's reporting calendar. */
data class AssetFigures(
    val assetUid: String,
    val amounts: Map<Ttm, Money>,
    val pe: BigDecimal?,
    val dividendYield: BigDecimal? = null,
    val consensus: ConsensusForecast? = null,
) {
    init {
        require(assetUid.isNotBlank() && amounts.isNotEmpty())
        require(amounts.values.none { it.isZero() } && amounts.values.map { it.currency }.distinct().size == 1)
    }
    val currency get() = amounts.values.first().currency
}

fun interface FundamentalsSource {
    fun load(uids: Set<InstrumentUid>): Map<InstrumentUid, AssetFigures>
}

data class FundamentalSample(val uid: InstrumentUid, val checkedAt: Instant, val figures: AssetFigures) {
    val week get() = FinancialObservation.weekOf(checkedAt)
}

interface FundamentalsHistory {
    fun append(sample: FundamentalSample): Boolean
    /** Up to two newest samples per requested listing, inclusive of the cutoff. */
    fun recent(uids: Set<InstrumentUid>, at: Instant): Map<InstrumentUid, List<FundamentalSample>>
}
