package ru.enzolu.invest.analytics.returns

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.Ratio

class TwrTest {

    private fun day(date: String, value: String, flow: String = "0") =
        DayValue(LocalDate.parse(date), BigDecimal(value), BigDecimal(flow))

    @Test
    fun `chain-links daily returns excluding deposits`() {
        val result = Twr.of(
            listOf(
                day("2026-10-26", "100"),
                day("2026-10-27", "110"),
                day("2026-10-28", "160", flow = "50"),
                day("2026-10-29", "132"),
            ),
        )!!

        result.from shouldBe LocalDate.parse("2026-10-26")
        result.to shouldBe LocalDate.parse("2026-10-29")
        // 1.1 × (110 / 110) × (132 / 160) − 1
        result.totalReturn shouldBe Ratio.ofPercent("-9.25")
        result.maxDrawdown shouldBe Ratio.ofPercent("-17.5")
        result.currentDrawdown shouldBe Ratio.ofPercent("-17.5")
    }

    @Test
    fun `days are sorted before linking and a recovery ends the drawdown`() {
        val result = Twr.of(listOf(day("2026-10-28", "120"), day("2026-10-26", "100"), day("2026-10-27", "90")))!!

        result.totalReturn shouldBe Ratio.ofPercent("20")
        result.maxDrawdown shouldBe Ratio.ofPercent("-10")
        result.currentDrawdown shouldBe Ratio.ZERO
    }

    @Test
    fun `fewer than two days or a zero starting value give no result`() {
        Twr.of(listOf(day("2026-10-26", "100"))) shouldBe null
        Twr.of(listOf(day("2026-10-26", "0"), day("2026-10-27", "100", flow = "100"))) shouldBe null
    }

    @Test
    fun `a flow larger than the value of its day gives no result`() {
        Twr.of(listOf(day("2026-10-26", "1000"), day("2026-10-27", "99500", flow = "100000"))) shouldBe null
    }
}
