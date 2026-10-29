package ru.enzolu.invest.domain.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test

class RatioTest {

    @Test
    fun `ratio of two amounts`() {
        Ratio.of(Money.of("17.5", CurrencyCode.RUB), Money.of("100", CurrencyCode.RUB)) shouldBe Ratio(BigDecimal("0.175"))
    }

    @Test
    fun `ratio requires the same currency`() {
        shouldThrow<IllegalArgumentException> { Ratio.of(Money.of("1", CurrencyCode.USD), Money.of("100", CurrencyCode.RUB)) }
    }

    @Test
    fun `ratio of a zero whole is rejected`() {
        shouldThrow<IllegalArgumentException> { Ratio.of(Money.of("1", CurrencyCode.RUB), Money.zero(CurrencyCode.RUB)) }
    }

    @Test
    fun `difference of two ratios is in percentage points`() {
        Ratio.ofPercent("20") - Ratio.ofPercent("17.5") shouldBe Pp(BigDecimal("2.5"))
    }

    @Test
    fun `percent view of a ratio`() {
        Ratio(BigDecimal("0.273")).toPercent().compareTo(BigDecimal("27.3")) shouldBe 0
    }

    @Test
    fun `equality ignores input scale`() {
        Ratio(BigDecimal("0.1")) shouldBe Ratio(BigDecimal("0.100"))
        Pp(BigDecimal("1")) shouldBe Pp(BigDecimal("1.00"))
    }
}
