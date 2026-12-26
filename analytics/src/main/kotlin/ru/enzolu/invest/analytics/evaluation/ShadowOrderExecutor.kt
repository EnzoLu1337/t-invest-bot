package ru.enzolu.invest.analytics.evaluation

import java.time.Clock
import java.time.LocalDate
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.time.moscowDate

/** Explicit opt-in boundary. Disabled by default and never called by recommendation reporting. */
class ShadowOrderExecutor(
    private val trading: SandboxTradingPort,
    private val enabled: Boolean = false,
    private val orders: ShadowOrderRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
) {
    fun submit(account: Account, intent: ShadowOrderIntent): SandboxOrderReceipt {
        check(enabled) { "SANDBOX_EXECUTION_DISABLED" }
        check(account.kind == AccountKind.SANDBOX_SHADOW && account.active) { "ACCOUNT_KIND" }
        check(account.id == intent.accountId) { "ACCOUNT_MISMATCH" }
        val repository = checkNotNull(orders) { "SHADOW_ORDER_REPOSITORY_REQUIRED" }
        val limit = if (intent.bond || intent.bondTerms != null || intent.bondCode != null) {
            checkNotNull(intent.verifiedBondLimit()?.takeIf { intent.issuedDate == clock.instant().moscowDate() }) {
                "BOND_PRICE_UNVERIFIED"
            }
        } else intent.limitPriceRub
        val request = SandboxOrderRequest(account, intent.instrumentUid, intent.side, intent.quantityLots, limit,
            if (intent.bond) SandboxPriceType.POINT else SandboxPriceType.CURRENCY,
            intent.idempotencyKey, intent.bondTerms?.bondQuote?.tickPoints)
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
            bond = intent.bond,
            submittedLimit = request.limitPrice,
            submittedPriceType = request.priceType,
        )
        check(repository.insertPlanned(planned)) { "DUPLICATE" }
        val receipt = trading.submit(request)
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

    /** Reconciles locally planned orders using broker state, without submitting a new order. */
    fun reconcile(account: Account, from: LocalDate, through: LocalDate): Int {
        check(enabled) { "SANDBOX_EXECUTION_DISABLED" }
        check(account.kind == AccountKind.SANDBOX_SHADOW && account.active) { "ACCOUNT_KIND" }
        check(account.id != null) { "ACCOUNT_NOT_PERSISTED" }
        val repository = checkNotNull(orders) { "SHADOW_ORDER_REPOSITORY_REQUIRED" }
        var reconciled = 0
        repository.find(from, through)
            .filter { it.accountId == account.id && it.status == ShadowOrderStatus.PLANNED }
            .forEach { planned ->
                val receipt = trading.state(account, planned.idempotencyKey)
                check(receipt.requestedLots == planned.requestedLots) { "BROKER_QUANTITY_MISMATCH" }
                val status = when (ShadowExecutionEvaluator.evaluate(planned.intent(), receipt).status) {
                    ShadowFillStatus.FILLED -> ShadowOrderStatus.FILLED
                    ShadowFillStatus.PARTIAL -> ShadowOrderStatus.PARTIAL
                    ShadowFillStatus.REJECTED -> ShadowOrderStatus.REJECTED
                    ShadowFillStatus.UNKNOWN -> ShadowOrderStatus.UNKNOWN
                }
                if (repository.recordReceipt(planned.idempotencyKey, receipt, status)) reconciled++
            }
        return reconciled
    }

    private fun ShadowOrder.intent() = ShadowOrderIntent(
        idempotencyKey = idempotencyKey,
        recommendationRunId = recommendationRunId,
        accountId = accountId,
        instrumentUid = instrumentUid,
        side = side,
        quantityLots = requestedLots,
        quantityUnits = quantityUnits,
        limitPriceRub = limitPrice,
        bond = bond,
        referencePriceRub = referencePrice,
        issuedDate = issuedDate,
    )
}
