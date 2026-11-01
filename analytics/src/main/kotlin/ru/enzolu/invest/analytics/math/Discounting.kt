package ru.enzolu.invest.analytics.math

import java.math.BigDecimal

/** An amount due [years] after the valuation date. */
data class TimedAmount(val years: BigDecimal, val amount: BigDecimal)

/** Annual compounding: a flow due in t years is worth amount × (1 + rate)^(−t) today. */
object Discounting {

    fun presentValue(amounts: List<TimedAmount>, rate: BigDecimal): BigDecimal =
        sum(amounts, rate) { it.amount }

    /** Σ years × discounted amount: the numerator of Macaulay duration. */
    fun timeWeightedPresentValue(amounts: List<TimedAmount>, rate: BigDecimal): BigDecimal =
        sum(amounts, rate) { it.years.multiply(it.amount, BigMath.MC) }

    private fun sum(amounts: List<TimedAmount>, rate: BigDecimal, weight: (TimedAmount) -> BigDecimal): BigDecimal {
        require(rate > BigDecimal.ONE.negate()) { "Rate must exceed -100 %: ${rate.toPlainString()}" }
        val logGrowth = BigMath.ln(BigDecimal.ONE + rate)
        return amounts.fold(BigDecimal.ZERO) { acc, amount ->
            val discount = BigMath.exp(amount.years.multiply(logGrowth, BigMath.MC).negate())
            acc.add(weight(amount).multiply(discount, BigMath.MC), BigMath.MC)
        }
    }
}
