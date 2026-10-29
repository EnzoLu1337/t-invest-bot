package ru.enzolu.invest.domain.price

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

class BondPriceTest {

    private val price = BondPrice(BigDecimal("98.5"), PriceBasis.LAST_TRADE, Instant.parse("2026-10-28T15:40:00Z"))
    private val nominal = Money.of("1000", CurrencyCode.RUB)

    @Test
    fun `clean value is percent of current nominal`() {
        price.cleanValue(nominal) shouldBe Money.of("985", CurrencyCode.RUB)
    }

    @Test
    fun `dirty value adds accrued interest`() {
        price.dirtyValue(nominal, Money.of("12.34", CurrencyCode.RUB)) shouldBe Money.of("997.34", CurrencyCode.RUB)
    }

    @Test
    fun `negative bond price is rejected`() {
        shouldThrow<IllegalArgumentException> { BondPrice(BigDecimal("-1"), PriceBasis.LAST_TRADE, Instant.EPOCH) }
    }

    @Test
    fun `negative share price is rejected`() {
        shouldThrow<IllegalArgumentException> { Price(Money.of("-1", CurrencyCode.RUB), PriceBasis.MAIN_SESSION_CLOSE, Instant.EPOCH) }
    }
}
