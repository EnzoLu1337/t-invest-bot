package ru.enzolu.invest.analytics.math

import java.math.BigDecimal

object RootFinder {
    private val TWO = BigDecimal(2)

    /**
     * Root of [f] on [low]..[high] by bisection to [tolerance], or to the [BigMath.MC] resolution when that is coarser;
     * null when [f] has the same sign at both ends. Requires low < high and a positive tolerance.
     */
    fun bisect(low: BigDecimal, high: BigDecimal, tolerance: BigDecimal, f: (BigDecimal) -> BigDecimal): BigDecimal? {
        require(low < high) { "Bisection needs low < high: ${low.toPlainString()}..${high.toPlainString()}" }
        require(tolerance.signum() > 0) { "Bisection tolerance must be positive: ${tolerance.toPlainString()}" }
        var a = low
        var b = high
        var fa = f(a)
        val fb = f(b)
        if (fa.signum() == 0) return a
        if (fb.signum() == 0) return b
        if (fa.signum() == fb.signum()) return null
        while (b - a > tolerance) {
            val mid = (a + b).divide(TWO, BigMath.MC)
            // a and b are adjacent at 34 digits: halving makes no progress.
            if (mid.compareTo(a) == 0 || mid.compareTo(b) == 0) return mid
            val fm = f(mid)
            if (fm.signum() == 0) return mid
            if (fm.signum() == fa.signum()) {
                a = mid
                fa = fm
            } else {
                b = mid
            }
        }
        return (a + b).divide(TWO, BigMath.MC)
    }
}
