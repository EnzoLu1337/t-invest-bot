package ru.enzolu.invest.analytics.returns

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.domain.money.Ratio

/** End-of-day portfolio value and that day's external flow (deposits positive, withdrawals negative). */
data class DayValue(val date: LocalDate, val value: BigDecimal, val externalFlow: BigDecimal)

/** Time-weighted return over [from]..[to]; drawdowns are from the running peak of the growth index (≤ 0). */
data class TwrResult(
    val from: LocalDate,
    val to: LocalDate,
    val totalReturn: Ratio,
    val maxDrawdown: Ratio,
    val currentDrawdown: Ratio,
)

/** Time-weighted return (spec §7.4) from daily snapshots. */
object Twr {
    /**
     * Chain-links r = (V_t − F_t) / V_{t−1} − 1: flows count at the end of their day, and the first day's flow is part
     * of the starting value. V_t − F_t is the day-end value of the holdings carried from the previous day. Callers pass
     * one value per date. Null with fewer than two days, a non-positive value on any day but the last, or a negative
     * V_t − F_t (a flow larger than its day's value: inconsistent input).
     */
    fun of(days: List<DayValue>): TwrResult? {
        val sorted = days.sortedBy { it.date }
        if (sorted.size < 2 || sorted.dropLast(1).any { it.value.signum() <= 0 }) return null
        var index = BigDecimal.ONE
        var peak = BigDecimal.ONE
        var maxDrawdown = BigDecimal.ZERO
        for ((previous, day) in sorted.zipWithNext()) {
            val valueBeforeFlow = day.value - day.externalFlow
            if (valueBeforeFlow.signum() < 0) return null
            index = index.multiply(valueBeforeFlow.divide(previous.value, BigMath.MC), BigMath.MC)
            if (index > peak) peak = index
            val drawdown = index.divide(peak, BigMath.MC) - BigDecimal.ONE
            if (drawdown < maxDrawdown) maxDrawdown = drawdown
        }
        val currentDrawdown = index.divide(peak, BigMath.MC) - BigDecimal.ONE
        return TwrResult(sorted.first().date, sorted.last().date, Ratio(index - BigDecimal.ONE), Ratio(maxDrawdown), Ratio(currentDrawdown))
    }
}
