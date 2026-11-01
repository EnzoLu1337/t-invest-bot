package ru.enzolu.invest.analytics.math

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test

class DiscountingTest {

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String = "1e-25") {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    @Test
    fun `ACT 365 year fractions`() {
        DayCount.years(LocalDate.parse("2025-01-01"), LocalDate.parse("2026-01-01")).shouldBeNear("1")
        DayCount.years(LocalDate.parse("2025-01-01"), LocalDate.parse("2025-07-02")).shouldBeNear("0.498630136986301369863013698630137")
    }

    @Test
    fun `present value discounts with annual compounding`() {
        val amounts = listOf(TimedAmount(BigDecimal.ONE, BigDecimal("110")), TimedAmount(BigDecimal("2"), BigDecimal("121")))
        Discounting.presentValue(amounts, BigDecimal("0.1")).shouldBeNear("200")
        Discounting.timeWeightedPresentValue(amounts, BigDecimal("0.1")).shouldBeNear("300")
    }

    @Test
    fun `bisection finds a root inside a sign change`() {
        RootFinder.bisect(BigDecimal.ZERO, BigDecimal("2"), BigDecimal("1e-20")) { it * it - BigDecimal("2") }!!
            .shouldBeNear("1.41421356237309504880", "1e-19")
    }

    @Test
    fun `bisection returns null without a sign change`() {
        RootFinder.bisect(BigDecimal.ZERO, BigDecimal.ONE, BigDecimal("1e-10")) { it + BigDecimal.ONE } shouldBe null
    }
}
