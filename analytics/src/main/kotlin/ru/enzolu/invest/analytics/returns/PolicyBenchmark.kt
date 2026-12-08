package ru.enzolu.invest.analytics.returns

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band

object KeyRateAccrual {
    private val DAYS_IN_YEAR = BigDecimal(365)
    fun of(rates: List<KeyRate>, from: LocalDate, to: LocalDate): Ratio? {
        require(!to.isBefore(from)) { "to must not be before from" }
        if (rates.none { !it.date.isAfter(from) }) return null
        if (from == to) return Ratio.ZERO
        val sorted = rates.sortedBy { it.date }
        var day = from
        var sum = BigDecimal.ZERO
        while (day.isBefore(to)) {
            val rate = sorted.lastOrNull { !it.date.isAfter(day) } ?: return null
            // KeyRate is percent per year; simple accrual, no daily compounding; period is [from, to).
            sum += rate.percent.movePointLeft(2).divide(DAYS_IN_YEAR, Ratio.SCALE + 6, RoundingMode.HALF_EVEN)
            day = day.plusDays(1)
        }
        return Ratio(sum)
    }
}

object PolicyBenchmark {
    fun of(allocation: Map<AssetClass, Band>, mcftr: Ratio?, rgbitr: Ratio?, cash: Ratio?): Ratio? {
        if (mcftr == null || rgbitr == null || cash == null) return null
        val shares = allocation[AssetClass.SHARES] ?: return null
        val bonds = allocation[AssetClass.BONDS] ?: return null
        val funds = allocation[AssetClass.FUNDS] ?: return null
        val cashBand = allocation[AssetClass.CASH] ?: return null
        return Ratio(
            shares.target.value.multiply(mcftr.value)
                .add(funds.target.value.multiply(mcftr.value))
                .add(bonds.target.value.multiply(rgbitr.value))
                .add(cashBand.target.value.multiply(cash.value)),
        )
    }
}
