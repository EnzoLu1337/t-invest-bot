package ru.enzolu.invest.analytics.math

import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** ACT/365 day count, the convention MOEX uses for OFZ yields. */
object DayCount {
    private val DAYS_IN_YEAR = BigDecimal(365)

    fun years(from: LocalDate, to: LocalDate): BigDecimal =
        BigDecimal(ChronoUnit.DAYS.between(from, to)).divide(DAYS_IN_YEAR, BigMath.MC)
}
