package ru.enzolu.invest.digest.analysis

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import ru.enzolu.invest.domain.time.MOSCOW

/** Age of the last main-session close against the close expected now (spec §6.5). */
enum class Freshness { FRESH, LAGGING, STALE, NO_DATA }

/** MOEX stock market calendar. A main-session close is expected from 19:00 MSK. */
object MarketCalendar {
    private val CLOSE_EXPECTED: LocalTime = LocalTime.of(19, 0)
    private const val BOND_LAG_DAYS = 5

    // MOEX ISS SNDX/IMOEX history through 2026-12-14, MOEX notices 105719 and 106462,
    // https://fs.moex.com/f/24030/podrobnyy-kalendar-2027.pdf (domestic RUB column).
    // Weekend sessions belong to the following trading day. Outside coverage retain weekday estimates.
    private val closed = setOf(
        "2025-01-01", "2025-01-02", "2025-01-07", "2025-05-01", "2025-05-09", "2025-06-12", "2025-11-04", "2025-12-31",
        "2026-01-01", "2026-01-02", "2026-01-07", "2026-02-23", "2026-05-01", "2026-06-12", "2026-11-04", "2026-12-31",
        "2027-01-01", "2027-01-07", "2027-02-23", "2027-03-08", "2027-11-04", "2027-12-31",
    ).mapTo(mutableSetOf(), LocalDate::parse)
    private val workingSaturdays = setOf(LocalDate.of(2025, 11, 1), LocalDate.of(2027, 2, 20))

    fun isTradingDay(date: LocalDate): Boolean =
        if (date.dayOfWeek.value <= 5) date !in closed else date in workingSaturdays

    fun previousTradingDay(date: LocalDate): LocalDate {
        var day = date.minusDays(1)
        while (!isTradingDay(day)) day = day.minusDays(1)
        return day
    }

    /** Next main session, also used for domestic RUB bond T+1 from the snapshot trading date. */
    fun nextTradingDay(date: LocalDate): LocalDate {
        var day = date.plusDays(1)
        while (!isTradingDay(day)) day = day.plusDays(1)
        return day
    }

    /** Settlement of domestic RUB bonds only. Do not extrapolate the first session of an unpublished year. */
    fun rubBondSettlement(date: LocalDate): LocalDate? =
        nextTradingDay(date).takeIf { date.year in 2025..2027 && it.year <= 2027 }

    fun confirmationTime(day: LocalDate): Instant = day.atTime(CLOSE_EXPECTED).atZone(MOSCOW).toInstant()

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
        val expected = expectedCloseDate(now)
        if (lastClose > expected || !isTradingDay(lastClose)) return Freshness.STALE
        val lag = tradingDaysBetween(lastClose, expected)
        return when {
            lag == 0 -> Freshness.FRESH
            bond && lag <= BOND_LAG_DAYS -> Freshness.LAGGING
            else -> Freshness.STALE
        }
    }
}
