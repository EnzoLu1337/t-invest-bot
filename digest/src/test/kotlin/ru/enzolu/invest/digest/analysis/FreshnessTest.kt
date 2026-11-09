package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test

class FreshnessTest {

    private fun date(text: String) = LocalDate.parse(text)

    // 2026-10-30 is a Friday; Moscow is UTC+3.
    private val fridayEvening = Instant.parse("2026-10-30T16:05:00Z")

    @Test
    fun `the close of a weekday is expected from 19-00 MSK`() {
        MarketCalendar.expectedCloseDate(Instant.parse("2026-10-30T15:59:00Z")) shouldBe date("2026-10-29")
        MarketCalendar.expectedCloseDate(Instant.parse("2026-10-30T16:00:00Z")) shouldBe date("2026-10-30")
        MarketCalendar.expectedCloseDate(Instant.parse("2026-10-31T09:00:00Z")) shouldBe date("2026-10-30")
        MarketCalendar.expectedCloseDate(Instant.parse("2026-11-02T07:00:00Z")) shouldBe date("2026-10-30")
    }

    @Test
    fun `trading days between skip weekends`() {
        MarketCalendar.tradingDaysBetween(date("2026-10-23"), date("2026-10-30")) shouldBe 5
        MarketCalendar.tradingDaysBetween(date("2026-10-30"), date("2026-10-30")) shouldBe 0
        MarketCalendar.previousTradingDay(date("2026-11-02")) shouldBe date("2026-10-30")
        MarketCalendar.nextTradingDay(date("2026-10-30")) shouldBe date("2026-11-02")
        MarketCalendar.nextTradingDay(date("2026-11-02")) shouldBe date("2026-11-03")
    }

    @Test
    fun `shares need the expected close, bonds may lag five trading days`() {
        MarketCalendar.freshness(date("2026-10-30"), fridayEvening, bond = false) shouldBe Freshness.FRESH
        MarketCalendar.freshness(date("2026-10-29"), fridayEvening, bond = false) shouldBe Freshness.STALE
        MarketCalendar.freshness(date("2026-10-26"), fridayEvening, bond = true) shouldBe Freshness.LAGGING
        MarketCalendar.freshness(date("2026-10-23"), fridayEvening, bond = true) shouldBe Freshness.LAGGING
        MarketCalendar.freshness(date("2026-10-22"), fridayEvening, bond = true) shouldBe Freshness.STALE
        MarketCalendar.freshness(null, fridayEvening, bond = true) shouldBe Freshness.NO_DATA
    }
}
