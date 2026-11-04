package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import ru.enzolu.invest.analytics.bond.BondMetrics
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum

/** A held bond: dirty value of the position (clean + accrued) and its metrics, null when not computable. */
data class BondExposure(val instrumentUid: InstrumentUid, val dirtyValue: Money, val metrics: BondMetrics?)

/**
 * Value change for a +1 p.p. parallel rate move in [total]'s currency; [missing] bonds have no duration or are in
 * another currency.
 */
data class RateSensitivity(val total: Money, val byInstrument: Map<InstrumentUid, Money>, val missing: List<InstrumentUid>)

/** Spec §7.4: −D_mod × dirty value × 0.01 per bond; floaters use their approximate duration. */
object RateSensitivityCalculator {
    private val ONE_PP = BigDecimal("0.01")

    fun of(exposures: List<BondExposure>, currency: CurrencyCode): RateSensitivity {
        val (known, missing) = exposures.partition { it.metrics != null && it.dirtyValue.currency == currency }
        val changes = known.associate { it.instrumentUid to -(it.dirtyValue * (duration(it.metrics!!) * ONE_PP)) }
        return RateSensitivity(changes.values.sum(currency), changes, missing.map { it.instrumentUid })
    }

    private fun duration(metrics: BondMetrics): BigDecimal = when (metrics) {
        is FixedBondMetrics -> metrics.modifiedYears
        is FloaterMetrics -> metrics.durationYears
    }
}
