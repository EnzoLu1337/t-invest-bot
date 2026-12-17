package ru.enzolu.invest.digest.analysis

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.BondClose
import ru.enzolu.invest.domain.port.BondListing
import ru.enzolu.invest.domain.port.BondNeed

class BondScreenerTest {
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private val date = LocalDate.parse("2026-12-16")
    private val week = date.minusDays(2)
    private val isin = "RU0000000011"
    private val row = IssueRating("НКР", "A-.ru", date, "TBND", "NW",
        "https://ratings.ru/ratings/press-releases/issue/", now)
    private var proof: RatingCheck? = RatingCheck(isin, now, listOf(row))
    private var curves = listOf(GCurvePoint(date, 1.toBigDecimal(), 12.toBigDecimal()),
        GCurvePoint(date, 3.toBigDecimal(), 14.toBigDecimal()))
    private var days = 730
    private var sessions = 20
    private var default = false
    private var type = "corporate_bond"
    private var thin = false
    private var count = 1
    private var attempts = 0
    private fun screen(enable: Boolean = true): BondScreener {
        val listings = (1..count).map { n ->
            BondListing(Instrument(InstrumentUid("bond$n"), "", "B$n", "TQCB", isin,
                InstrumentType.BOND, "test", "energy", 1, CurrencyCode.RUB, Money.of("1000", CurrencyCode.RUB),
                emptySet(), null, now), true)
        }
        return BondScreener({ listings }, { _, _ ->
            listings.map { listing ->
                val small = thin && listing.instrument.ticker != "B16"
                BondClose(listing.instrument.ticker, date.plusYears(5), (if (small) 40 else 15).toBigDecimal(),
                    days, (if (small) 5 else 500).toBigDecimal())
            }
        }, { curves }, { issue -> SecurityInfo(issue.ticker, issue.ticker, null, null, default, false, now,
            type, qualifiedOnly = false) }, { issue, _, end ->
            generateSequence(end, MarketCalendar::previousTradingDay).take(sessions).map {
                DailyBar(issue.ticker, "TQCB", it, 100.toBigDecimal(), QuoteUnit.PERCENT_OF_NOMINAL,
                    500.toBigDecimal(), null, 15.toBigDecimal(), days)
            }.toList()
        }, if (enable) { _ -> attempts++ } else null, { proof }, Clock.fixed(now, ZoneOffset.UTC))
    }
    private fun select(eligible: Boolean = true) = screen().select(week, date, BondNeed.UNDERWEIGHT,
        setOf("corporate"), 5, 200.toBigDecimal(), 5) { eligible }

    @Test fun `same date interpolation uses Macaulay days and percentage points`() {
        val item = select().candidates.single()
        item.spread.compareTo(2.toBigDecimal()) shouldBe 0
        item.score shouldBe 3
        item.rating shouldBe "A-"
        days = 364
        select().candidates.size shouldBe 0
        days = 1096
        select().candidates.size shouldBe 0
        curves = curves.map { it.copy(date = date.minusDays(1)) }
        shouldThrow<IllegalArgumentException> { select() }
    }

    @Test fun `no corporate pick on missing sessions default missing proof withdrawal or mismatched ISIN`() {
        sessions = 19
        select().candidates.size shouldBe 0
        sessions = 20
        default = true
        select().candidates.size shouldBe 0
        attempts shouldBe 0
        default = false
        for (check in listOf(null, RatingCheck(isin, now, listOf(row.copy(confirmedAt = null))),
            RatingCheck(isin, now, listOf(row.copy(action = "WD"))), RatingCheck("RU000A0JTK38", now, listOf(row)),
            RatingCheck(isin, now.minusSeconds(172800), listOf(row)))) {
            proof = check
            select().candidates.size shouldBe 0
        }
    }

    @Test fun `bounded agency shortlist is independent of private eligibility`() {
        count = 15
        select(false).candidates.size shouldBe 0
        attempts shouldBe 10
    }

    @Test fun `include exchange bonds and exclude municipal debt on the same board`() {
        type = "municipal_bond"
        select().candidates.size shouldBe 0
        type = "exchange_bond"
        select().candidates.size shouldBe 1
    }

    @Test fun `thin high yield closes do not crowd all liquid issues out of detailed checks`() {
        thin = true
        count = 16
        select().candidates.single().ticker shouldBe "B16"
    }
}
