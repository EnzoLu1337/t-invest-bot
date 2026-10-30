package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.Quotation

class ProtoMappingTest {

    @Test
    fun `quotation units and nanos become an exact decimal`() {
        Quotation.newBuilder().setUnits(114).setNano(250_000_000).build().toDecimal() shouldBe BigDecimal("114.250000000")
        Quotation.newBuilder().setUnits(-1).setNano(-500_000_000).build().toDecimal() shouldBe BigDecimal("-1.500000000")
    }

    @Test
    fun `money value with a currency becomes Money`() {
        moneyValue("1500.75", "rub").toMoneyOrNull() shouldBe Money.of("1500.75", CurrencyCode.RUB)
    }

    @Test
    fun `money value without a currency is absent`() {
        MoneyValue.getDefaultInstance().toMoneyOrNull() shouldBe null
    }

    @Test
    fun `timestamps round-trip with nanoseconds`() {
        val instant = Instant.parse("2026-10-29T16:05:00.123456789Z")

        instant.toTimestamp().toInstant() shouldBe instant
    }
}
