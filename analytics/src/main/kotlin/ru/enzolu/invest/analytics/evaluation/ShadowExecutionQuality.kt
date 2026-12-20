package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.policy.TradeSide

enum class ShadowFillStatus { FILLED, PARTIAL, REJECTED, UNKNOWN }

data class ShadowExecutionQuality(
    val status: ShadowFillStatus,
    val fillRatio: BigDecimal,
    /** Positive means worse than recommendation reference for either BUY or SELL. */
    val adverseSlippage: BigDecimal?,
)

object ShadowExecutionEvaluator {
    fun evaluate(intent: ShadowOrderIntent, receipt: SandboxOrderReceipt): ShadowExecutionQuality {
        require(receipt.requestedLots == intent.quantityLots)
        val ratio = BigDecimal(receipt.executedLots).divide(BigDecimal(intent.quantityLots), SCALE, RoundingMode.HALF_EVEN)
        val status = when {
            receipt.executedLots == 0L && receipt.status.contains("REJECT", ignoreCase = true) -> ShadowFillStatus.REJECTED
            receipt.executedLots == 0L -> ShadowFillStatus.UNKNOWN
            receipt.executedLots < receipt.requestedLots -> ShadowFillStatus.PARTIAL
            else -> ShadowFillStatus.FILLED
        }
        val slippage = receipt.executedPrice?.let { actual ->
            actual.divide(intent.referencePriceRub, SCALE, RoundingMode.HALF_EVEN)
                .subtract(BigDecimal.ONE)
                .multiply(if (intent.side == TradeSide.BUY) BigDecimal.ONE else BigDecimal.ONE.negate())
        }
        return ShadowExecutionQuality(status, ratio, slippage)
    }

    private const val SCALE = 12
}
