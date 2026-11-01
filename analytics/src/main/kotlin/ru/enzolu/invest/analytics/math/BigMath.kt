package ru.enzolu.invest.analytics.math

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Decimal exp/ln/pow for rates, yields and volatility; doubles are not used for them (domain-types rule).
 * Results have 34 significant digits ([MC]); series run with 50.
 */
object BigMath {
    val MC: MathContext = MathContext.DECIMAL128

    private val WORK = MathContext(50, RoundingMode.HALF_EVEN)
    private val EPSILON = BigDecimal.ONE.movePointLeft(48)
    private val TWO = BigDecimal(2)
    private val REDUCED_LIMIT = BigDecimal("0.5")
    private val LN2: BigDecimal = atanhSeries(BigDecimal.ONE.divide(BigDecimal(3), WORK)).multiply(TWO, WORK)

    fun exp(x: BigDecimal): BigDecimal {
        if (x.signum() < 0) return BigDecimal.ONE.divide(expUnrounded(x.negate()), MC)
        return expUnrounded(x).round(MC)
    }

    fun ln(x: BigDecimal): BigDecimal {
        require(x.signum() > 0) { "ln of a non-positive number: ${x.toPlainString()}" }
        var mantissa = x
        var exponent = 0
        while (mantissa >= TWO) {
            mantissa = mantissa.divide(TWO, WORK)
            exponent++
        }
        while (mantissa < BigDecimal.ONE) {
            mantissa = mantissa.multiply(TWO, WORK)
            exponent--
        }
        val z = (mantissa - BigDecimal.ONE).divide(mantissa + BigDecimal.ONE, WORK)
        return LN2.multiply(BigDecimal(exponent), WORK).add(atanhSeries(z).multiply(TWO, WORK), WORK).round(MC)
    }

    fun pow(base: BigDecimal, exponent: BigDecimal): BigDecimal = exp(exponent.multiply(ln(base), WORK))

    fun sqrt(x: BigDecimal): BigDecimal = x.sqrt(MC)

    /** exp(x) for x ≥ 0: halve until small, Taylor series, square back. */
    private fun expUnrounded(x: BigDecimal): BigDecimal {
        var reduced = x
        var halvings = 0
        while (reduced > REDUCED_LIMIT) {
            reduced = reduced.divide(TWO, WORK)
            halvings++
        }
        var sum = BigDecimal.ONE
        var term = BigDecimal.ONE
        var n = 1
        while (term.abs() > EPSILON) {
            term = term.multiply(reduced, WORK).divide(BigDecimal(n), WORK)
            sum = sum.add(term, WORK)
            n++
        }
        repeat(halvings) { sum = sum.multiply(sum, WORK) }
        return sum
    }

    /** atanh(z) = z + z³/3 + z⁵/5 + … for 0 ≤ z ≤ 1/3. */
    private fun atanhSeries(z: BigDecimal): BigDecimal {
        val zSquared = z.multiply(z, WORK)
        var power = z
        var sum = z
        var n = 3
        while (true) {
            power = power.multiply(zSquared, WORK)
            val term = power.divide(BigDecimal(n), WORK)
            if (term.abs() < EPSILON) return sum
            sum = sum.add(term, WORK)
            n += 2
        }
    }
}
