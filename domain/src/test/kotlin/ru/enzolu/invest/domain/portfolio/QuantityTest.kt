package ru.enzolu.invest.domain.portfolio

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

class QuantityTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun position(quantity: BigDecimal) =
        Position(InstrumentUid("share-uid"), quantity, rub("100"), rub("10"), null, null, null)

    private fun operation(quantity: BigDecimal) = Operation(
        brokerOpId = "op-1", accountId = 1, parentBrokerOpId = null, ts = Instant.parse("2026-10-28T10:00:00Z"),
        type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
        instrumentUid = InstrumentUid("share-uid"), quantity = quantity, price = rub("10"), amount = rub("-100"),
    )

    @Test
    fun `normalizes trailing zeros and negative scale`() {
        BigDecimal("10.000000000").normalizeQuantity() shouldBe BigDecimal("10")
        BigDecimal("1E+1").normalizeQuantity() shouldBe BigDecimal("10")
        BigDecimal("0.500000000").normalizeQuantity() shouldBe BigDecimal("0.5")
        BigDecimal("0E-9").normalizeQuantity() shouldBe BigDecimal("0")
    }

    @Test
    fun `position accepts a normalized quantity`() {
        position(BigDecimal("45")).quantity shouldBe BigDecimal("45")
    }

    @Test
    fun `position rejects a quantity with trailing zeros`() {
        shouldThrow<IllegalArgumentException> { position(BigDecimal("45.000")) }
    }

    @Test
    fun `operation rejects a quantity with trailing zeros`() {
        shouldThrow<IllegalArgumentException> { operation(BigDecimal("10.000000000")) }
    }

    @Test
    fun `operation without quantity is allowed`() {
        operation(BigDecimal("1")).copy(quantity = null).quantity shouldBe null
    }
}
