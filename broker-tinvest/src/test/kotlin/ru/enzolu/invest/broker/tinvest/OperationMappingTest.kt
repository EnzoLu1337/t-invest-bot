package ru.enzolu.invest.broker.tinvest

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
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationState as ProtoOperationState
import ru.tinkoff.piapi.contract.v1.OperationType as ProtoOperationType

class OperationMappingTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val buy = OperationItem.newBuilder()
        .setId("op-1").setDate(timestamp("2026-10-28T10:00:00Z"))
        .setType(ProtoOperationType.OPERATION_TYPE_BUY).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
        .setInstrumentUid("sber-uid").setQuantity(5).setPrice(moneyValue("293.4")).setPayment(moneyValue("-1467"))
        .build()

    @Test
    fun `executed trades use filled quantities even when unfilled remainders cancel out`() {
        val purchase = buy.toBuilder().setQuantity(10).setQuantityDone(5).setQuantityRest(5)
            .setPayment(moneyValue("-50")).build()
        val sale = purchase.toBuilder().setType(ProtoOperationType.OPERATION_TYPE_SELL).setQuantity(8)
            .setQuantityDone(3).setPayment(moneyValue("90")).build()
        purchase.toOperation(3).quantity shouldBe BigDecimal("5")
        sale.toOperation(3).quantity shouldBe BigDecimal("3")
        purchase.toBuilder().clearQuantityDone().build().toOperation(3).quantity shouldBe null
        purchase.toBuilder().setQuantityDone(11).build().toOperation(3).quantity shouldBe null
    }

    @Test
    fun `a buy maps to a domain operation with signed amount`() {
        buy.toOperation(3) shouldBe Operation(
            brokerOpId = "op-1", accountId = 3, parentBrokerOpId = null, ts = Instant.parse("2026-10-28T10:00:00Z"),
            type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
            instrumentUid = InstrumentUid("sber-uid"), quantity = BigDecimal("5"), price = rub("293.4"), amount = rub("-1467"),
        )
    }

    @Test
    fun `derivative kinds and unknown wire numbers are not lost when the catalogue cannot model them`() {
        for (kind in listOf("INSTRUMENT_TYPE_FUTURES", "INSTRUMENT_TYPE_OPTION")) {
            val proto = ru.tinkoff.piapi.contract.v1.InstrumentType.valueOf(kind)
            buy.toBuilder().setInstrumentKind(proto).build().toOperation(3).instrumentKind.toString() shouldBe kind
        }
        buy.toBuilder().setInstrumentKindValue(999).build().toOperation(3).instrumentKind.toString() shouldBe "UNRECOGNIZED:999"
    }

    @Test
    fun `trade identity evidence survives even without an instrument uid`() {
        val mapped = buy.toBuilder().clearInstrumentUid().setPositionUid("pos").setAssetUid("asset")
            .setFigi("figi").setInstrumentKind(ru.tinkoff.piapi.contract.v1.InstrumentType.INSTRUMENT_TYPE_ETF)
            .build().toOperation(3)
        mapped.instrumentUid shouldBe null
        mapped.positionUid shouldBe "pos"
        mapped.assetUid shouldBe "asset"
        mapped.figi shouldBe "figi"
        mapped.instrumentKind shouldBe "INSTRUMENT_TYPE_ETF"
        buy.toBuilder().setPositionUid("  ").build().toOperation(3).positionUid shouldBe null
    }

    @Test
    fun `a fee keeps its parent and has no quantity or price`() {
        val fee = OperationItem.newBuilder()
            .setId("op-2").setParentOperationId("op-1").setDate(timestamp("2026-10-28T10:00:00Z"))
            .setType(ProtoOperationType.OPERATION_TYPE_BROKER_FEE).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
            .setInstrumentUid("sber-uid").setPayment(moneyValue("-0.59"))
            .build()

        val operation = fee.toOperation(3)

        operation.parentBrokerOpId shouldBe "op-1"
        operation.type shouldBe OperationType.BROKER_FEE
        operation.quantity shouldBe null
        operation.price shouldBe null
        operation.amount shouldBe rub("-0.59")
    }

    @Test
    fun `a bond trade priced in points has no price but keeps its payment`() {
        val bondBuy = OperationItem.newBuilder()
            .setId("op-4").setDate(timestamp("2026-10-28T10:00:00Z"))
            .setType(ProtoOperationType.OPERATION_TYPE_BUY).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
            .setInstrumentUid("ofz-uid").setQuantity(2).setPrice(moneyValue("98.5", "pt."))
            .setPayment(moneyValue("-1970"))
            .build()

        val operation = bondBuy.toOperation(3)

        operation.price shouldBe null
        operation.amount shouldBe rub("-1970")
    }

    @Test
    fun `an operation without instrument has a null uid`() {
        val input = OperationItem.newBuilder().setId("op-3").setDate(timestamp("2026-10-01T09:00:00Z"))
            .setType(ProtoOperationType.OPERATION_TYPE_INPUT).setState(ProtoOperationState.OPERATION_STATE_EXECUTED)
            .setPayment(moneyValue("50000")).build()

        input.toOperation(3).instrumentUid shouldBe null
    }

    @Test
    fun `progress and unspecified states map to PROGRESS`() {
        buy.toBuilder().setState(ProtoOperationState.OPERATION_STATE_PROGRESS).build().toOperation(3).state shouldBe
            OperationState.PROGRESS
        buy.toBuilder().setState(ProtoOperationState.OPERATION_STATE_UNSPECIFIED).build().toOperation(3).state shouldBe
            OperationState.PROGRESS
        buy.toBuilder().setState(ProtoOperationState.OPERATION_STATE_CANCELED).build().toOperation(3).state shouldBe
            OperationState.CANCELED
    }

    @Test
    fun `operation types map to domain types`() {
        mapOf(
            ProtoOperationType.OPERATION_TYPE_BUY_CARD to OperationType.BUY,
            ProtoOperationType.OPERATION_TYPE_DELIVERY_BUY to OperationType.BUY,
            ProtoOperationType.OPERATION_TYPE_SELL_MARGIN to OperationType.SELL,
            ProtoOperationType.OPERATION_TYPE_COUPON to OperationType.COUPON,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND to OperationType.DIVIDEND,
            ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT to OperationType.AMORTIZATION,
            ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT_FULL to OperationType.REPAYMENT,
            ProtoOperationType.OPERATION_TYPE_BROKER_FEE to OperationType.BROKER_FEE,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND_TAX to OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_TAX_PROGRESSIVE to OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_REFUND_PROGRESSIVE to OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_INPUT_SWIFT to OperationType.INPUT,
            ProtoOperationType.OPERATION_TYPE_OUTPUT to OperationType.OUTPUT,
            ProtoOperationType.OPERATION_TYPE_SERVICE_FEE to OperationType.OTHER,
            ProtoOperationType.OPERATION_TYPE_DIV_EXT to OperationType.OTHER,
        ).forEach { (proto, domain) -> OperationTypes.map(proto) shouldBe domain }
    }

    @Test
    fun `a type unknown to the contract becomes OTHER with its number kept`() {
        val operation = buy.toBuilder().setTypeValue(9999).build().toOperation(3)

        operation.type shouldBe OperationType.OTHER
        operation.rawType shouldBe "UNRECOGNIZED:9999"
    }
}
