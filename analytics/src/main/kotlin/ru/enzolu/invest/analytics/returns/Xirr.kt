package ru.enzolu.invest.analytics.returns

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.DayCount
import ru.enzolu.invest.analytics.math.Discounting
import ru.enzolu.invest.analytics.math.RootFinder
import ru.enzolu.invest.analytics.math.TimedAmount
import ru.enzolu.invest.domain.money.Ratio

/** An amount on a date. For XIRR, the investor's side: negative = money put in, positive = taken out or held. */
data class DatedAmount(val date: LocalDate, val amount: BigDecimal)

/** Money-weighted return (spec §7.4). */
object Xirr {
    private val LOW = BigDecimal("-0.99")
    private val HIGH = BigDecimal("10")
    private val TOLERANCE = BigDecimal("1e-12")

    /**
     * Annual rate (ACT/365, annual compounding); null without both signs, when all flows fall on one date (no time
     * span, so no annual rate) or without a root in −99 %..1000 %.
     */
    fun of(flows: List<DatedAmount>): Ratio? {
        val nonZero = flows.filter { it.amount.signum() != 0 }
        if (nonZero.none { it.amount.signum() < 0 } || nonZero.none { it.amount.signum() > 0 }) return null
        val start = nonZero.minOf { it.date }
        if (nonZero.all { it.date == start }) return null
        val timed = nonZero.map { TimedAmount(DayCount.years(start, it.date), it.amount) }
        return RootFinder.bisect(LOW, HIGH, TOLERANCE) { rate -> Discounting.presentValue(timed, rate) }?.let(::Ratio)
    }
}
