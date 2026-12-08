package ru.enzolu.invest.domain.policy

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.Ratio

class InvestmentPolicyTest {

    @Test
    fun `credit ratings normalize agency prefixes and suffixes`() {
        listOf("A-", "ruA-", "A-(RU)", "A-.ru", "A-|ru|").forEach { text ->
            CreditRating.parse(text)?.grade shouldBe "A-"
        }
        CreditRating.parse(" aa+ ")?.grade shouldBe "AA+"
        CreditRating.parse(" ruAAA ")?.grade shouldBe "AAA"
    }

    @Test
    fun `credit ratings reject unknown grades and combined agency affixes`() {
        listOf("ruA-(RU)", "A-(ra)", "not a rating", "AAA+").forEach { text ->
            CreditRating.parse(text) shouldBe null
        }
    }

    @Test
    fun `credit ratings compare by common letter scale`() {
        val scale = listOf(
            "AAA", "AA+", "AA", "AA-", "A+", "A", "A-", "BBB+", "BBB", "BBB-",
            "BB+", "BB", "BB-", "B+", "B", "B-", "CCC+", "CCC", "CCC-", "CC", "C", "RD", "SD", "D",
        )
        CreditRating.SCALE shouldBe scale
        scale.map { requireNotNull(CreditRating.parse(it)) }.zipWithNext().forEach { (higher, lower) ->
            (higher > lower) shouldBe true
        }
    }

    @Test
    fun `allocation band rejects invalid target and negative tolerance`() {
        shouldThrow<IllegalArgumentException> { Band(Ratio(BigDecimal("1.01")), Ratio.ZERO) }
        shouldThrow<IllegalArgumentException> { Band(Ratio.ZERO, Ratio(BigDecimal("-0.01"))) }
    }

    @Test
    fun `limits reject nonpositive soft cap and soft cap above hard cap`() {
        shouldThrow<IllegalArgumentException> { LimitLevels(Ratio.ZERO, Ratio(BigDecimal("0.5"))) }
        shouldThrow<IllegalArgumentException> { LimitLevels(Ratio(BigDecimal("0.6")), Ratio(BigDecimal("0.5"))) }
        shouldThrow<IllegalArgumentException> { LimitLevels(Ratio(BigDecimal("0.5")), Ratio(BigDecimal("1.01"))) }
    }
}
