package ru.enzolu.invest.analytics.instrument

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.Ratio

class InstrumentStatsTest {

    private val start = LocalDate.parse("2026-01-01")

    private fun bars(closes: List<String>, tradedValue: String? = "1000") = closes.mapIndexed { i, close ->
        DailyBar("SBER", "TQBR", start.plusDays(i.toLong()), BigDecimal(close), QuoteUnit.CURRENCY, tradedValue?.let(::BigDecimal))
    }

    @Test
    fun `statistics over a full twenty-day window`() {
        // 21 closes alternating 100 and 110: log returns ±ln(1.1), mean 0.
        val closes = List(21) { if (it % 2 == 0) "100" else "110" }

        val stats = InstrumentStats.of(bars(closes).shuffled())!!

        stats.lastDate shouldBe start.plusDays(20)
        stats.lastClose shouldBe BigDecimal("100")
        stats.dayChange shouldBe Ratio(BigDecimal("-0.090909090909"))
        // ln(1.1) × √(20/19) × √252, reference computed with Python decimal.
        withClue(stats.volatility20.toString()) {
            ((stats.volatility20!!.value - BigDecimal("1.552307502883")).abs() <= BigDecimal("1e-12")) shouldBe true
        }
        stats.drawdown20 shouldBe Ratio(BigDecimal("-0.090909090909"))
        stats.drawdown250 shouldBe null
        stats.averageTradedValue20 shouldBe BigDecimal("1000")
    }

    @Test
    fun `250-day drawdown needs 250 bars`() {
        val closes = List(249) { "200" } + "150"

        val stats = InstrumentStats.of(bars(closes))!!

        stats.drawdown250 shouldBe Ratio.ofPercent("-25")
        stats.drawdown20 shouldBe Ratio.ofPercent("-25")
    }

    @Test
    fun `short history leaves windows empty`() {
        val stats = InstrumentStats.of(bars(listOf("100")))!!

        stats.dayChange shouldBe null
        stats.volatility20 shouldBe null
        stats.drawdown20 shouldBe null
        stats.averageTradedValue20 shouldBe null
        InstrumentStats.of(emptyList()) shouldBe null
    }

    @Test
    fun `average traded value needs a value on every bar of the window`() {
        InstrumentStats.of(bars(List(20) { "100" }, tradedValue = null))!!.averageTradedValue20 shouldBe null
    }

    @Test
    fun `windows hold only the latest bars`() {
        // An older high of 300 with a larger traded value precedes the 21 closes of the full-window test.
        val recent = List(21) { if (it % 2 == 0) "100" else "110" }
        val history = bars(listOf("300") + recent).mapIndexed { i, bar ->
            if (i == 0) bar.copy(tradedValue = BigDecimal("5000")) else bar
        }

        val stats = InstrumentStats.of(history)!!

        stats.volatility20 shouldBe Ratio(BigDecimal("1.552307502883"))
        stats.drawdown20 shouldBe Ratio(BigDecimal("-0.090909090909"))
        stats.averageTradedValue20 shouldBe BigDecimal("1000")
    }

    @Test
    fun `a window one bar short gives no value`() {
        // 20 closes give 19 returns: the volatility window is one short while the 20-bar windows are full.
        val twenty = InstrumentStats.of(bars(List(20) { "100" }))!!
        twenty.volatility20 shouldBe null
        twenty.drawdown20 shouldBe Ratio.ZERO
        twenty.averageTradedValue20 shouldBe BigDecimal("1000")

        val nineteen = InstrumentStats.of(bars(List(19) { "100" }))!!
        nineteen.drawdown20 shouldBe null
        nineteen.averageTradedValue20 shouldBe null

        InstrumentStats.of(bars(List(249) { "100" }))!!.drawdown250 shouldBe null
    }
}
