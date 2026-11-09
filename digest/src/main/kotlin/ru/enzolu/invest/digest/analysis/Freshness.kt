package ru.enzolu.invest.digest.analysis

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import ru.enzolu.invest.domain.time.MOSCOW

/** Age of the last main-session close against the close expected now (spec §6.5). */
enum class Freshness { FRESH, LAGGING, STALE, NO_DATA }

/** Weekday trading calendar (spec deviation 10): a weekday's main-session close is expected from 19:00 MSK. */
object MarketCalendar {
    private val CLOSE_EXPECTED: LocalTime = LocalTime.of(19, 0)
    private const val BOND_LAG_DAYS = 5

    fun isTradingDay(date: LocalDate): Boolean = date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY

    fun previousTradingDay(date: LocalDate): LocalDate {
        var day = date.minusDays(1)
        while (!isTradingDay(day)) day = day.minusDays(1)
        return day
    }

    /** The T+1 settlement date of trades on [date]. Weekends only: MOEX holidays are not known here. */
    fun nextTradingDay(date: LocalDate): LocalDate {
        var day = date.plusDays(1)
        while (!isTradingDay(day)) day = day.plusDays(1)
        return day
    }

    fun expectedCloseDate(now: Instant): LocalDate {
        val moscow = now.atZone(MOSCOW)
        val today = moscow.toLocalDate()
        return if (isTradingDay(today) && moscow.toLocalTime() >= CLOSE_EXPECTED) today else previousTradingDay(today)
    }

    /** Trading days after [from] up to and including [to]; 0 when [from] is not before [to]. */
    fun tradingDaysBetween(from: LocalDate, to: LocalDate): Int {
        var count = 0
        var day = from.plusDays(1)
        while (day <= to) {
            if (isTradingDay(day)) count++
            day = day.plusDays(1)
        }
        return count
    }

    /** Shares, funds and indices are fresh only with the expected close; bonds may lag up to 5 trading days. */
    fun freshness(lastClose: LocalDate?, now: Instant, bond: Boolean): Freshness {
        if (lastClose == null) return Freshness.NO_DATA
        val lag = tradingDaysBetween(lastClose, expectedCloseDate(now))
        return when {
            lag == 0 -> Freshness.FRESH
            bond && lag <= BOND_LAG_DAYS -> Freshness.LAGGING
            else -> Freshness.STALE
        }
    }
}
