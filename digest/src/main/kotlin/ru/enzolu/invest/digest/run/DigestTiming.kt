package ru.enzolu.invest.digest.run

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

object DigestTiming {
    val OFFICIAL_AT: LocalTime = LocalTime.of(19, 15)
    val CATCHUP_BEFORE: LocalTime = LocalTime.of(23, 0)
    val RUNNING_MAX_AGE = java.time.Duration.ofMinutes(30)
    val DELIVERY_WINDOW = java.time.Duration.ofHours(1)
    const val DEFAULT_MANUAL_CAP = 3

    fun inOfficialWindow(now: Instant): Boolean {
        val local = now.atZone(MOSCOW)
        return local.dayOfWeek.value <= 5 &&
            local.toLocalTime() >= OFFICIAL_AT && local.toLocalTime() < CATCHUP_BEFORE
    }

    fun officialEligible(now: Instant, session: MarketSession): Boolean {
        if (!inOfficialWindow(now)) return false
        val today = now.moscowDate()
        val cutoff = today.atTime(OFFICIAL_AT).atZone(MOSCOW).toInstant()
        return session is MarketSession.Trading && session.mainEnd.moscowDate() == today && session.mainEnd <= cutoff
    }

    fun beforeUnattemptedCutoff(now: Instant, date: LocalDate, official: Boolean): Boolean {
        val end = if (official) date.atTime(CATCHUP_BEFORE).atZone(MOSCOW).toInstant()
        else date.plusDays(1).atStartOfDay(MOSCOW).toInstant()
        return now < end
    }

    fun retryDeadline(firstAttemptAt: Instant): Instant = firstAttemptAt.plus(DELIVERY_WINDOW)

    fun runningExpired(now: Instant, startedAt: Instant): Boolean = now.isAfter(startedAt.plus(RUNNING_MAX_AGE))

    fun isWeekday(date: LocalDate): Boolean = date.dayOfWeek.value <= 5
}
