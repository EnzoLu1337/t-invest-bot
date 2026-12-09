package ru.enzolu.invest.analytics.consistency

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

sealed interface ConsistencyProblem

data class UnresolvedInstrument(val uid: InstrumentUid) : ConsistencyProblem

data class TotalMismatch(val computed: Money, val reported: Money, val deviation: Ratio) : ConsistencyProblem

data class ConsistencyReport(val problems: List<ConsistencyProblem>, val totalChecked: Boolean) {
    val ok: Boolean get() = problems.isEmpty()
}

object PortfolioConsistency {
    val TOLERANCE: Ratio = Ratio.ofPercent("0.5")

    fun check(snapshot: PortfolioSnapshot, instruments: Map<InstrumentUid, Instrument>): ConsistencyReport {
        val problems = mutableListOf<ConsistencyProblem>()
        snapshot.positions.filter { it.instrumentUid !in instruments }
            .forEach { problems += UnresolvedInstrument(it.instrumentUid) }

        val base = snapshot.totalValue.currency
        val totalChecked = snapshot.cash.currency == base && snapshot.positions.all {
            it.marketValue.currency == base && (it.accruedInterest?.currency ?: base) == base
        }
        if (totalChecked) {
            val computed = snapshot.positions.fold(snapshot.cash) { sum, position ->
                sum + position.marketValue + (position.accruedInterest ?: Money.zero(base))
            }
            val deviation = deviation(computed, snapshot.totalValue)
            if (deviation > TOLERANCE) problems += TotalMismatch(computed, snapshot.totalValue, deviation)
        }
        return ConsistencyReport(problems, totalChecked)
    }

    private fun deviation(computed: Money, reported: Money): Ratio = when {
        !reported.isZero() -> Ratio(Ratio.of(computed - reported, reported).value.abs())
        computed.isZero() -> Ratio.ZERO
        else -> Ratio(BigDecimal.ONE)
    }
}
