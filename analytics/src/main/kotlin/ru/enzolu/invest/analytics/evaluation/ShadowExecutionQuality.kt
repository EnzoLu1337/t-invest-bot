package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.policy.TradeSide

enum class ShadowFillStatus { FILLED, PARTIAL, REJECTED, UNKNOWN }

data class ShadowExecutionQuality(
    val status: ShadowFillStatus,
    val fillRatio: BigDecimal,
    /** Positive means worse than recommendation reference for either BUY or SELL. */
    val adverseSlippage: BigDecimal?,
)

object ShadowExecutionEvaluator {
    fun evaluate(order: ShadowOrder): ShadowExecutionQuality = evaluate(
        order.side, order.bond, order.referencePrice, SandboxOrderReceipt(
            order.brokerOrderId ?: order.idempotencyKey, order.requestedLots, order.executedLots, order.status.name,
            order.executedPrice, order.receivedAt ?: order.createdAt, order.executedCurrency,
        ),
    )

    fun evaluate(intent: ShadowOrderIntent, receipt: SandboxOrderReceipt): ShadowExecutionQuality {
        require(receipt.requestedLots == intent.quantityLots)
        return evaluate(intent.side, intent.bond, intent.referencePriceRub, receipt)
    }

    private fun evaluate(side: TradeSide, bond: Boolean, reference: BigDecimal,
        receipt: SandboxOrderReceipt): ShadowExecutionQuality {
        val ratio = BigDecimal(receipt.executedLots).divide(BigDecimal(receipt.requestedLots), SCALE, RoundingMode.HALF_EVEN)
        val status = when {
            receipt.executedLots == 0L && receipt.status.contains("REJECT", ignoreCase = true) -> ShadowFillStatus.REJECTED
            receipt.executedLots == 0L -> ShadowFillStatus.UNKNOWN
            receipt.executedLots < receipt.requestedLots -> ShadowFillStatus.PARTIAL
            else -> ShadowFillStatus.FILLED
        }
        // A MoneyValue alone does not establish whether a bond fill includes accrued interest.
        val slippage = receipt.executedPrice?.takeIf {
            !bond && receipt.executedLots > 0 && receipt.executedCurrency.equals("RUB", ignoreCase = true)
        }?.let { actual ->
            actual.divide(reference, SCALE, RoundingMode.HALF_EVEN)
                .subtract(BigDecimal.ONE)
                .multiply(if (side == TradeSide.BUY) BigDecimal.ONE else BigDecimal.ONE.negate())
        }
        return ShadowExecutionQuality(status, ratio, slippage)
    }

    private const val SCALE = 12
}
