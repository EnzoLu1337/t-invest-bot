package ru.enzolu.invest.domain.money

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Objects

@JvmInline
value class CurrencyCode(val code: String) {
    init {
        require(code.length == 3 && code.all { it in 'A'..'Z' }) { "Invalid currency code: '$code'" }
    }

    override fun toString(): String = code

    companion object {
        val RUB = CurrencyCode("RUB")
        val USD = CurrencyCode("USD")
        val CNY = CurrencyCode("CNY")

        fun of(raw: String): CurrencyCode = CurrencyCode(raw.trim().uppercase())
    }
}

/** Amount of money in one currency. Arithmetic across currencies is rejected; convert with [FxRate]. */
class Money(amount: BigDecimal, val currency: CurrencyCode) : Comparable<Money> {

    val amount: BigDecimal = amount.setScale(SCALE, RoundingMode.HALF_EVEN)

    operator fun plus(other: Money): Money {
        requireSameCurrency(other)
        return Money(amount + other.amount, currency)
    }

    operator fun minus(other: Money): Money {
        requireSameCurrency(other)
        return Money(amount - other.amount, currency)
    }

    operator fun times(factor: BigDecimal): Money = Money(amount * factor, currency)

    operator fun times(ratio: Ratio): Money = times(ratio.value)

    operator fun unaryMinus(): Money = Money(amount.negate(), currency)

    fun isZero(): Boolean = amount.signum() == 0

    fun isNegative(): Boolean = amount.signum() < 0

    override fun compareTo(other: Money): Int {
        requireSameCurrency(other)
        return amount.compareTo(other.amount)
    }

    private fun requireSameCurrency(other: Money) {
        require(other.currency == currency) { "Currency mismatch: $currency vs ${other.currency}" }
    }

    override fun equals(other: Any?): Boolean = other is Money && other.currency == currency && other.amount == amount

    override fun hashCode(): Int = Objects.hash(amount, currency)

    override fun toString(): String = "${amount.toPlainString()} $currency"

    companion object {
        /** Matches T-API nano precision and the numeric(24,9) columns. */
        const val SCALE = 9

        fun of(amount: String, currency: CurrencyCode): Money = Money(BigDecimal(amount), currency)

        fun zero(currency: CurrencyCode): Money = Money(BigDecimal.ZERO, currency)
    }
}

fun Iterable<Money>.sum(currency: CurrencyCode): Money = fold(Money.zero(currency)) { acc, money -> acc + money }
