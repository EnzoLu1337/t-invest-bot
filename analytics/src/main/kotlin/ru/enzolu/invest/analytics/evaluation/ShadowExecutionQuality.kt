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
    fun evaluate(order: ShadowOrder): ShadowExecutionQuality {
        val id = order.brokerOrderId
        val received = order.receivedAt
        if (id.isNullOrBlank() || received == null) {
            return ShadowExecutionQuality(ShadowFillStatus.UNKNOWN, fillRatio(order.executedLots, order.requestedLots), null)
        }
        return evaluate(order.side, order.bond, order.referencePrice, SandboxOrderReceipt(
            id, order.requestedLots, order.executedLots, order.status.name, order.executedPrice, received, order.executedCurrency,
        ))
    }

    fun evaluate(intent: ShadowOrderIntent, receipt: SandboxOrderReceipt): ShadowExecutionQuality {
        require(receipt.requestedLots == intent.quantityLots)
        return evaluate(intent.side, intent.bond, intent.referencePriceRub, receipt)
    }

    private fun evaluate(side: TradeSide, bond: Boolean, reference: BigDecimal,
        receipt: SandboxOrderReceipt): ShadowExecutionQuality {
        val ratio = fillRatio(receipt.executedLots, receipt.requestedLots)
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

    private fun fillRatio(executed: Long, requested: Long) =
        BigDecimal(executed).divide(BigDecimal(requested), SCALE, RoundingMode.HALF_EVEN)

    private const val SCALE = 12
}
