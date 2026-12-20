package ru.enzolu.invest.analytics.evaluation

import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.portfolio.Account

/** Explicit opt-in boundary. Disabled by default and never called by recommendation reporting. */
class ShadowOrderExecutor(
    private val trading: SandboxTradingPort,
    private val enabled: Boolean = false,
) {
    fun submit(account: Account, intent: ShadowOrderIntent): SandboxOrderReceipt {
        check(enabled) { "SANDBOX_EXECUTION_DISABLED" }
        check(account.id == intent.accountId) { "ACCOUNT_MISMATCH" }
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
        return receipt
    }
}
