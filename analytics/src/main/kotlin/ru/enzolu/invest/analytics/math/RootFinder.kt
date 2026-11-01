package ru.enzolu.invest.analytics.math

import java.math.BigDecimal

object RootFinder {
    private val TWO = BigDecimal(2)

    /** Root of [f] on [low]..[high] by bisection to [tolerance]; null when [f] has the same sign at both ends. */
    fun bisect(low: BigDecimal, high: BigDecimal, tolerance: BigDecimal, f: (BigDecimal) -> BigDecimal): BigDecimal? {
        var a = low
        var b = high
        var fa = f(a)
        val fb = f(b)
        if (fa.signum() == 0) return a
        if (fb.signum() == 0) return b
        if (fa.signum() == fb.signum()) return null
        while (b - a > tolerance) {
            val mid = (a + b).divide(TWO, BigMath.MC)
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
