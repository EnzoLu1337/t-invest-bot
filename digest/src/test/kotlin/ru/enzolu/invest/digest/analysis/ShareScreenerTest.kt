package ru.enzolu.invest.digest.analysis

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.port.ShareMetric
import ru.enzolu.invest.domain.port.ShareNeed

class ShareScreenerTest {
    private val date = LocalDate.parse("2026-12-16")
    private val week = LocalDate.parse("2026-12-14")
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private val metrics = (1..5).map { i ->
        ShareMetric(InstrumentUid("uid$i"), "S$i", "isin$i", "sector", false, i.toBigDecimal(),
            (6-i).toBigDecimal(), i.toBigDecimal(), 1.toBigDecimal())
    }
    private val calendar = generateSequence(date, MarketCalendar::previousTradingDay).take(250).toList()
    private val calls = mutableListOf<String>()
    private fun screen(rows: List<ShareMetric> = metrics, min: Int = 100, limit: Int = 5,
        eligible: (String) -> Boolean = { true }, missing: Boolean = false,
        closingPrice: (String) -> Int = { 80 }, turnover: (String) -> Int = { 100 }) =
        ShareScreener({ rows.map { it.ticker }.toSet() }, { rows }, { ticker ->
            calls.add(ticker)
            SecurityInfo(ticker, ticker, null, null, false, false, now, qualifiedOnly = ticker == "S2")
        }, { code, _, _ ->
            calendar.drop(if (missing) 1 else 0).map {
                DailyBar(code, "TQBR", it, (if (it == date) closingPrice(code) else 100).toBigDecimal(),
                    QuoteUnit.CURRENCY, turnover(code).toBigDecimal())
            }
        }, { InstrumentActions(emptyList()) }).select(week, date, ShareNeed.UNDERWEIGHT, min.toBigDecimal(), limit) {
            !it.qualifiedOnly && eligible(it.ticker)
        }

    @Test fun `rank on comparable sector data and enforce liquidity qualification and cap`() {
        val first = screen(limit = 1).candidates.single()
        first.ticker shouldBe "S1"
        first.median shouldBe 3.toBigDecimal()
        first.dividendYield shouldBe 1.toBigDecimal()
        first.reasons.containsAll(listOf("PE", "ROE", "DRAWDOWN")) shouldBe true
        screen(min = 101).candidates.size shouldBe 0
        screen().candidates.any { it.ticker == "S2" } shouldBe false
        screen(metrics.map { it.copy(qualifiedOnly = true) }).candidates.size shouldBe 0
    }

    @Test fun `drawdown remains a risk signal but cannot outrank an equally strong more liquid share`() {
        val rows = metrics.map { if (it.ticker == "S2") it.copy(ticker = "ALT") else it }
        val picks = screen(rows, closingPrice = { if (it == "S1") 90 else 100 },
            turnover = { if (it == "ALT") 110 else 100 }).candidates

        picks.map { it.ticker } shouldBe listOf("ALT", "S1")
        picks.last().reasons.contains("DRAWDOWN") shouldBe true
        picks.first().reasons.contains("DRAWDOWN") shouldBe false
    }

    @Test fun `market lookups stay independent of user exclusions and stale series are unusable`() {
        screen()
        val initial = calls.toList()
        calls.clear()
        screen(eligible = { false }).candidates.size shouldBe 0
        calls shouldBe initial
        screen(metrics.take(2)).candidates.size shouldBe 0
    }

    @Test fun `a shortlist with no usable turnover window is a data failure and cannot consume the week`() {
        shouldThrow<MissingShareData> { screen(missing = true) }
        screen(min = 101).candidates.size shouldBe 0
        screen(eligible = { false }).candidates.size shouldBe 0
    }

    @Test fun `public daily prices reuse all twelve leaders regardless of exclusions and retry only missing rows`() {
        val rows = (1..30).map { i ->
            metrics.first().copy(uid = InstrumentUid("uid$i"), ticker = "S$i", isin = "isin$i", pe = i.toBigDecimal())
        }
        var indexReads = 0
        val dayReads = mutableListOf<String>()
        val screener = ShareScreener({ indexReads++; rows.map { it.ticker }.toSet() }, { rows }, { ticker ->
            SecurityInfo(ticker, ticker, null, null, false, false, now, qualifiedOnly = false)
        }, { code, from, to ->
            val days = if (from != to) calendar.take(20) else {
                dayReads.add(code)
                if (code == "S2" && dayReads.count { it == code } == 1) error("source unavailable")
                listOf(to)
            }
            days.map { DailyBar(code, "TQBR", it, 10.toBigDecimal(), QuoteUnit.CURRENCY, 100.toBigDecimal()) }
        }, { InstrumentActions(emptyList()) })
        val selection = screener.select(week, date, ShareNeed.UNDERWEIGHT, 1.toBigDecimal(), 5) { it.ticker == "S1" }
        selection.candidates.single().ticker shouldBe "S1"
        screener.publicCloses(date, now).size shouldBe 12
        dayReads shouldBe emptyList()
        val evening = Instant.parse("2026-12-17T16:15:00Z")
        screener.publicCloses(date, evening).size shouldBe 11
        screener.publicCloses(date, evening.plusSeconds(3599)).size shouldBe 11
        dayReads shouldBe (1..12).map { "S$it" }
        screener.publicCloses(date, evening.plusSeconds(3600)).size shouldBe 12
        dayReads.drop(12) shouldBe listOf("S2")
        indexReads shouldBe 1
    }

    @Test fun `share need respects band edges and does not direct surplus cash to overweight shares`() {
        fun need(shares: Int, cash: Int) = shareNeed(shares.toBigDecimal(), cash.toBigDecimal(),
            100.toBigDecimal(), "0.5".toBigDecimal(), "0.1".toBigDecimal(), "0.1".toBigDecimal())
        need(39, 5) shouldBe ShareNeed.UNDERWEIGHT
        need(40, 10) shouldBe null
        need(42, 11) shouldBe ShareNeed.EXCESS_CASH
        need(50, 11) shouldBe null
        need(70, 18) shouldBe null
    }
}
