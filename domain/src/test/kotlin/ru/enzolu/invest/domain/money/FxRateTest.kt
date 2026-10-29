package ru.enzolu.invest.domain.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test

class FxRateTest {

    private val usdRub = FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal("80.5307"), Instant.parse("2026-10-28T12:00:00Z"))

    @Test
    fun `converts money from the source currency`() {
        usdRub.convert(Money.of("10", CurrencyCode.USD)) shouldBe Money.of("805.307", CurrencyCode.RUB)
    }

    @Test
    fun `rejects money in another currency`() {
        shouldThrow<IllegalArgumentException> { usdRub.convert(Money.of("10", CurrencyCode.CNY)) }
    }

    @Test
    fun `rejects non-positive rate`() {
        shouldThrow<IllegalArgumentException> { FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal.ZERO, Instant.EPOCH) }
    }
}
