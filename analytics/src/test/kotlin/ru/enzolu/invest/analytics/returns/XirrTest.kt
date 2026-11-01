package ru.enzolu.invest.analytics.returns

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.Ratio

class XirrTest {

    private fun flow(date: String, amount: String) = DatedAmount(LocalDate.parse(date), BigDecimal(amount))

    private fun Ratio?.shouldBeNear(expected: String, tolerance: String = "1e-10") {
        withClue("$this vs $expected") {
            ((this!!.value - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `one deposit grown by ten percent in a year`() {
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2026-01-01", "1100"))).shouldBeNear("0.1")
    }

    @Test
    fun `two deposits and a final value`() {
        // Reference value computed independently (bisection in Python, ACT/365).
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2025-07-02", "-1000"), flow("2026-01-01", "2200")))
            .shouldBeNear("0.13462697984707", "1e-9")
    }

    @Test
    fun `a loss gives a negative rate`() {
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2026-01-01", "800"))).shouldBeNear("-0.2")
    }

    @Test
    fun `flows without both signs have no rate`() {
        Xirr.of(emptyList()) shouldBe null
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2025-06-01", "-5"))) shouldBe null
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2026-01-01", "0"))) shouldBe null
    }

    @Test
    fun `flows on a single date have no rate`() {
        Xirr.of(listOf(flow("2025-01-01", "-1000"), flow("2025-01-01", "1000"))) shouldBe null
    }
}
