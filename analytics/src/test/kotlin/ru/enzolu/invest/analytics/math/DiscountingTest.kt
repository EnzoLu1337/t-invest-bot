package ru.enzolu.invest.analytics.math

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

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

    @Test
    fun `bisection finds the root of a decreasing function`() {
        RootFinder.bisect(BigDecimal.ZERO, BigDecimal("3"), BigDecimal("1e-20")) { BigDecimal.ONE - it }!!
            .shouldBeNear("1", "1e-19")
    }

    @Test
    fun `bisection rejects a reversed bracket`() {
        shouldThrow<IllegalArgumentException> {
            RootFinder.bisect(BigDecimal("2"), BigDecimal.ZERO, BigDecimal("1e-10")) { it * it - BigDecimal("2") }
        }
    }

    // Termination tests run in a separate thread: a same-thread timeout cannot stop a CPU-bound loop.
    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `bisection rejects a zero tolerance`() {
        shouldThrow<IllegalArgumentException> {
            RootFinder.bisect(BigDecimal.ZERO, BigDecimal("2"), BigDecimal.ZERO) { it * it - BigDecimal("2") }
        }
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    fun `bisection stops at decimal resolution when the tolerance is finer`() {
        RootFinder.bisect(BigDecimal.ZERO, BigDecimal("2"), BigDecimal("1e-60")) { it * it - BigDecimal("2") }!!
            .shouldBeNear("1.414213562373095048801688724209698", "1e-32")
    }
}
