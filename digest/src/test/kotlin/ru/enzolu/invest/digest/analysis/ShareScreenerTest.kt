package ru.enzolu.invest.digest.analysis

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
        eligible: (String) -> Boolean = { true }, missing: Boolean = false) =
        ShareScreener({ rows.map { it.ticker }.toSet() }, { rows }, { ticker ->
            calls.add(ticker)
            SecurityInfo(ticker, ticker, null, null, false, false, now, qualifiedOnly = ticker == "S2")
        }, { code, _, _ ->
            calendar.drop(if (missing) 1 else 0).map {
                DailyBar(code, "TQBR", it, (if (it == date) 80 else 100).toBigDecimal(),
                    QuoteUnit.CURRENCY, 100.toBigDecimal())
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

    @Test fun `market lookups stay independent of user exclusions and stale series are unusable`() {
        screen()
        val initial = calls.toList()
        calls.clear()
        screen(eligible = { false }).candidates.size shouldBe 0
        calls shouldBe initial
        screen(missing = true).candidates.size shouldBe 0
        screen(metrics.take(2)).candidates.size shouldBe 0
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
