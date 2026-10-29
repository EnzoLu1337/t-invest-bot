package ru.enzolu.invest.domain.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test

class MoneyTest {

    @Test
    fun `currency code is normalized to upper case`() {
        CurrencyCode.of("rub") shouldBe CurrencyCode.RUB
    }

    @Test
    fun `invalid currency code is rejected`() {
        shouldThrow<IllegalArgumentException> { CurrencyCode("RU") }
    }

    @Test
    fun `adds amounts of the same currency`() {
        Money.of("100.50", CurrencyCode.RUB) + Money.of("0.25", CurrencyCode.RUB) shouldBe
            Money.of("100.75", CurrencyCode.RUB)
    }

    @Test
    fun `rejects arithmetic across currencies`() {
        shouldThrow<IllegalArgumentException> { Money.of("1", CurrencyCode.RUB) + Money.of("1", CurrencyCode.USD) }
    }

    @Test
    fun `rejects comparison across currencies`() {
        shouldThrow<IllegalArgumentException> { Money.of("1", CurrencyCode.RUB) < Money.of("2", CurrencyCode.USD) }
    }

    @Test
    fun `equality ignores input scale`() {
        Money.of("1.0", CurrencyCode.RUB) shouldBe Money.of("1.00", CurrencyCode.RUB)
    }

    @Test
    fun `amount is kept with nine decimals using half-even rounding`() {
        Money.of("0.1234567885", CurrencyCode.RUB).amount shouldBe BigDecimal("0.123456788")
        Money.of("0.1234567895", CurrencyCode.RUB).amount shouldBe BigDecimal("0.123456790")
    }

    @Test
    fun `multiplies by a ratio`() {
        Money.of("200", CurrencyCode.RUB) * Ratio.ofPercent("17.5") shouldBe Money.of("35", CurrencyCode.RUB)
    }

    @Test
    fun `sum of an empty list is zero in the given currency`() {
        emptyList<Money>().sum(CurrencyCode.RUB) shouldBe Money.zero(CurrencyCode.RUB)
    }

    @Test
    fun `sum adds all amounts`() {
        listOf(Money.of("1", CurrencyCode.RUB), Money.of("2.5", CurrencyCode.RUB)).sum(CurrencyCode.RUB) shouldBe
            Money.of("3.5", CurrencyCode.RUB)
    }
}
