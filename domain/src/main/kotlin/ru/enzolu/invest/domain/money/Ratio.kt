package ru.enzolu.invest.domain.money

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Objects

/** A fraction: 0.175 means 17.5 %. Differences of ratios are [Pp], never ratios. */
class Ratio(value: BigDecimal) : Comparable<Ratio> {

    val value: BigDecimal = value.setScale(SCALE, RoundingMode.HALF_EVEN)

    operator fun plus(other: Ratio): Ratio = Ratio(value + other.value)

    operator fun minus(other: Ratio): Pp = Pp((value - other.value).movePointRight(2))

    fun toPercent(): BigDecimal = value.movePointRight(2)

    override fun compareTo(other: Ratio): Int = value.compareTo(other.value)

    override fun equals(other: Any?): Boolean = other is Ratio && other.value == value

    override fun hashCode(): Int = Objects.hash(value)

    override fun toString(): String = "${toPercent().stripTrailingZeros().toPlainString()}%"

    companion object {
        const val SCALE = 12
        val ZERO = Ratio(BigDecimal.ZERO)

        fun of(part: Money, whole: Money): Ratio {
            require(part.currency == whole.currency) { "Currency mismatch: ${part.currency} vs ${whole.currency}" }
            require(!whole.isZero()) { "Ratio of a zero whole" }
            return Ratio(part.amount.divide(whole.amount, SCALE, RoundingMode.HALF_EVEN))
        }

        fun ofPercent(percent: String): Ratio = Ratio(BigDecimal(percent).movePointLeft(2))
    }
}

/** Percentage points: the difference between two percentage-valued quantities. */
class Pp(value: BigDecimal) : Comparable<Pp> {

    val value: BigDecimal = value.setScale(SCALE, RoundingMode.HALF_EVEN)

    operator fun plus(other: Pp): Pp = Pp(value + other.value)

    operator fun minus(other: Pp): Pp = Pp(value - other.value)

    operator fun unaryMinus(): Pp = Pp(value.negate())

    override fun compareTo(other: Pp): Int = value.compareTo(other.value)

    override fun equals(other: Any?): Boolean = other is Pp && other.value == value

    override fun hashCode(): Int = Objects.hash(value)

    override fun toString(): String = "${value.stripTrailingZeros().toPlainString()} pp"

    companion object {
        const val SCALE = 10
    }
}
