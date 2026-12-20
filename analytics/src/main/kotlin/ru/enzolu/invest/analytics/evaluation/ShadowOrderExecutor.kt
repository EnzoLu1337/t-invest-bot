package ru.enzolu.invest.analytics.evaluation

import java.time.Clock
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.Account

/** Explicit opt-in boundary. Disabled by default and never called by recommendation reporting. */
class ShadowOrderExecutor(
    private val trading: SandboxTradingPort,
    private val enabled: Boolean = false,
    private val orders: ShadowOrderRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun submit(account: Account, intent: ShadowOrderIntent): SandboxOrderReceipt {
        check(enabled) { "SANDBOX_EXECUTION_DISABLED" }
        check(account.id == intent.accountId) { "ACCOUNT_MISMATCH" }
        val repository = checkNotNull(orders) { "SHADOW_ORDER_REPOSITORY_REQUIRED" }
        val planned = ShadowOrder(
            idempotencyKey = intent.idempotencyKey,
            recommendationRunId = intent.recommendationRunId,
            issuedDate = intent.issuedDate,
            accountId = intent.accountId,
            instrumentUid = intent.instrumentUid,
            side = intent.side,
            requestedLots = intent.quantityLots,
            quantityUnits = intent.quantityUnits,
            limitPrice = intent.limitPriceRub,
            referencePrice = intent.referencePriceRub,
            createdAt = clock.instant(),
        )
        check(repository.insertPlanned(planned)) { "DUPLICATE" }
        val receipt = trading.submit(
            SandboxOrderRequest(
                account = account,
                instrumentUid = intent.instrumentUid,
                side = intent.side,
                quantityLots = intent.quantityLots,
                limitPrice = intent.limitPriceRub,
                priceType = if (intent.bond) SandboxPriceType.POINT else SandboxPriceType.CURRENCY,
                idempotencyKey = intent.idempotencyKey,
            ),
        )
        check(receipt.requestedLots == intent.quantityLots) { "BROKER_QUANTITY_MISMATCH" }
        val status = when (ShadowExecutionEvaluator.evaluate(intent, receipt).status) {
            ShadowFillStatus.FILLED -> ShadowOrderStatus.FILLED
            ShadowFillStatus.PARTIAL -> ShadowOrderStatus.PARTIAL
            ShadowFillStatus.REJECTED -> ShadowOrderStatus.REJECTED
            ShadowFillStatus.UNKNOWN -> ShadowOrderStatus.UNKNOWN
        }
        check(repository.recordReceipt(intent.idempotencyKey, receipt, status)) { "SHADOW_RECEIPT_PERSISTENCE_FAILED" }
        return receipt
    }
}
