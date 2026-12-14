package ru.enzolu.invest.broker.tinvest

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationState as ProtoOperationState
import ru.tinkoff.piapi.contract.v1.OperationType as ProtoOperationType

internal fun OperationItem.toOperation(accountId: Long): Operation = Operation(
    brokerOpId = id,
    accountId = accountId,
    parentBrokerOpId = parentOperationId.ifBlank { null },
    ts = date.toInstant(),
    type = OperationTypes.map(type),
    rawType = if (type == ProtoOperationType.UNRECOGNIZED) "UNRECOGNIZED:$typeValue" else type.name,
    state = when (state) {
        ProtoOperationState.OPERATION_STATE_EXECUTED -> OperationState.EXECUTED
        ProtoOperationState.OPERATION_STATE_CANCELED -> OperationState.CANCELED
        else -> OperationState.PROGRESS
    },
    instrumentUid = instrumentUid.ifBlank { null }?.let(::InstrumentUid),
    positionUid = positionUid.ifBlank { null },
    assetUid = assetUid.ifBlank { null },
    figi = figi.ifBlank { null },
    instrumentKind = when {
        instrumentKindValue == 0 -> null
        instrumentKind == ru.tinkoff.piapi.contract.v1.InstrumentType.UNRECOGNIZED -> "UNRECOGNIZED:$instrumentKindValue"
        else -> instrumentKind.name
    },
    quantity = filledQuantity()?.let { BigDecimal.valueOf(it) },
    // Bond trades carry the price in points (currency "pt.", percent of nominal), which is not money; payment is.
    price = price.takeUnless { it.currency == POINTS }?.toMoneyOrNull()?.takeUnless { it.isZero() },
    amount = payment.toMoneyOrNull() ?: Money.zero(CurrencyCode.RUB),
)

private fun OperationItem.filledQuantity(): Long? {
    val total = quantity.takeIf { it > 0 }
    if (state != ProtoOperationState.OPERATION_STATE_EXECUTED) return total
    when (OperationTypes.map(type)) {
        OperationType.BUY, OperationType.SELL -> Unit
        else -> return total
    }
    // Proto3 zeroes can mean both optional breakdown fields were omitted on a fully executed trade.
    if (quantityDone == 0L && quantityRest == 0L) return total
    if (quantityDone <= 0 || quantityRest < 0 || quantity < 0) return null
    if (total != null && (quantityDone > total || quantityRest > 0 && total - quantityDone != quantityRest)) return null
    return quantityDone
}

private const val POINTS = "pt."

internal object OperationTypes {
    private val mapping: Map<ProtoOperationType, OperationType> = buildMap {
        fun map(domain: OperationType, vararg proto: ProtoOperationType) = proto.forEach { put(it, domain) }

        map(
            OperationType.BUY,
            ProtoOperationType.OPERATION_TYPE_BUY, ProtoOperationType.OPERATION_TYPE_BUY_CARD,
            ProtoOperationType.OPERATION_TYPE_BUY_MARGIN, ProtoOperationType.OPERATION_TYPE_DELIVERY_BUY,
        )
        map(
            OperationType.SELL,
            ProtoOperationType.OPERATION_TYPE_SELL, ProtoOperationType.OPERATION_TYPE_SELL_CARD,
            ProtoOperationType.OPERATION_TYPE_SELL_MARGIN, ProtoOperationType.OPERATION_TYPE_DELIVERY_SELL,
        )
        map(OperationType.COUPON, ProtoOperationType.OPERATION_TYPE_COUPON)
        map(OperationType.DIVIDEND, ProtoOperationType.OPERATION_TYPE_DIVIDEND)
        map(OperationType.AMORTIZATION, ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT)
        map(OperationType.REPAYMENT, ProtoOperationType.OPERATION_TYPE_BOND_REPAYMENT_FULL)
        map(OperationType.BROKER_FEE, ProtoOperationType.OPERATION_TYPE_BROKER_FEE)
        map(
            OperationType.TAX,
            ProtoOperationType.OPERATION_TYPE_TAX, ProtoOperationType.OPERATION_TYPE_BOND_TAX,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND_TAX, ProtoOperationType.OPERATION_TYPE_BENEFIT_TAX,
            ProtoOperationType.OPERATION_TYPE_TAX_CORRECTION, ProtoOperationType.OPERATION_TYPE_TAX_CORRECTION_COUPON,
            ProtoOperationType.OPERATION_TYPE_TAX_PROGRESSIVE, ProtoOperationType.OPERATION_TYPE_BOND_TAX_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_DIVIDEND_TAX_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_BENEFIT_TAX_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_CORRECTION_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO, ProtoOperationType.OPERATION_TYPE_TAX_REPO_HOLD,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_REFUND, ProtoOperationType.OPERATION_TYPE_TAX_REPO_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_HOLD_PROGRESSIVE,
            ProtoOperationType.OPERATION_TYPE_TAX_REPO_REFUND_PROGRESSIVE,
        )
        map(
            OperationType.INPUT,
            ProtoOperationType.OPERATION_TYPE_INPUT, ProtoOperationType.OPERATION_TYPE_INPUT_SWIFT,
            ProtoOperationType.OPERATION_TYPE_INPUT_ACQUIRING,
        )
        map(
            OperationType.OUTPUT,
            ProtoOperationType.OPERATION_TYPE_OUTPUT, ProtoOperationType.OPERATION_TYPE_OUTPUT_SWIFT,
            ProtoOperationType.OPERATION_TYPE_OUTPUT_ACQUIRING,
        )
    }

    fun map(type: ProtoOperationType): OperationType = mapping[type] ?: OperationType.OTHER
}
