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

    @Test
    fun `main session calendar follows observed IMOEX dates including working Saturdays`() {
        MarketCalendar.nextTradingDay(date("2025-10-31")) shouldBe date("2025-11-01")
        MarketCalendar.nextTradingDay(date("2025-12-30")) shouldBe date("2026-01-05")
        MarketCalendar.nextTradingDay(date("2026-01-06")) shouldBe date("2026-01-08")
        MarketCalendar.nextTradingDay(date("2026-02-20")) shouldBe date("2026-02-24")
        MarketCalendar.isTradingDay(date("2026-03-09")) shouldBe true
        MarketCalendar.isTradingDay(date("2026-05-11")) shouldBe true
        MarketCalendar.expectedCloseDate(Instant.parse("2026-11-04T17:00:00Z")) shouldBe date("2026-11-03")
    }

    @Test
    fun `RUB main session T plus one follows published exchange schedule through holidays`() {
        MarketCalendar.nextTradingDay(date("2026-12-30")) shouldBe date("2027-01-04")
        MarketCalendar.nextTradingDay(date("2027-01-06")) shouldBe date("2027-01-08")
        MarketCalendar.nextTradingDay(date("2027-02-19")) shouldBe date("2027-02-20")
        MarketCalendar.nextTradingDay(date("2027-02-20")) shouldBe date("2027-02-22")
        MarketCalendar.nextTradingDay(date("2027-02-22")) shouldBe date("2027-02-24")
        MarketCalendar.nextTradingDay(date("2027-03-05")) shouldBe date("2027-03-09")
        MarketCalendar.nextTradingDay(date("2027-04-30")) shouldBe date("2027-05-03")
        MarketCalendar.nextTradingDay(date("2027-11-03")) shouldBe date("2027-11-05")
        MarketCalendar.isTradingDay(date("2027-12-31")) shouldBe false
    }

    @Test
    fun `additional sessions do not age main close or curve before next close`() {
        val before = Instant.parse("2027-01-08T15:59:00Z")
        MarketCalendar.freshness(date("2027-01-06"), before, false) shouldBe Freshness.FRESH
        MarketCalendar.tradingDaysBetween(date("2026-12-30"), date("2027-01-08")) shouldBe 4
        MarketCalendar.previousTradingDay(date("2027-01-08")) shouldBe date("2027-01-06")
    }
    @Test
    fun `future and non-session bars cannot establish readiness`() {
        MarketCalendar.freshness(date("2026-11-02"), fridayEvening, false) shouldBe Freshness.STALE
        MarketCalendar.freshness(date("2026-10-31"), fridayEvening, true) shouldBe Freshness.STALE
        val sunday = Instant.parse("2026-11-01T22:00:00Z")
        MarketCalendar.freshness(date("2026-10-30"), sunday, false) shouldBe Freshness.FRESH
        MarketCalendar.freshness(date("2026-10-31"), sunday, false) shouldBe Freshness.STALE
    }
}
