package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

/** The gRPC Quotation carries a signed 64-bit whole part and nine fractional digits. */
fun BigDecimal.isExactSandboxPrice(): Boolean =
    signum() > 0 && stripTrailingZeros().scale() <= 9 && this < Long.MAX_VALUE.toBigDecimal() + BigDecimal.ONE

enum class SandboxPriceType { CURRENCY, POINT }

data class SandboxOrderRequest(
    val account: Account,
    val instrumentUid: InstrumentUid,
    val side: TradeSide,
    val quantityLots: Long,
    val limitPrice: BigDecimal,
    val priceType: SandboxPriceType,
    val idempotencyKey: String,
    val tickPoints: BigDecimal? = null,
) {
    init {
        require(account.kind == AccountKind.SANDBOX_SHADOW)
        require(account.active)
        require(account.id != null)
        require(account.brokerAccountId.isNotBlank())
        require(quantityLots > 0)
        require(limitPrice.isExactSandboxPrice())
        if (priceType == SandboxPriceType.POINT) {
            require(tickPoints != null && tickPoints.isExactSandboxPrice() && limitPrice.remainder(tickPoints).signum() == 0)
        }
        require(idempotencyKey.isNotBlank())
    }
}

data class SandboxOrderReceipt(
    val orderId: String,
    val requestedLots: Long,
    val executedLots: Long,
    val status: String,
    val executedPrice: BigDecimal? = null,
    val receivedAt: Instant = Instant.now(),
    /** Original MoneyValue currency, including non-currency units such as pt. */
    val executedCurrency: String? = null,
) {
    init {
        require(orderId.isNotBlank())
        require(requestedLots > 0)
        require(executedLots in 0..requestedLots)
        require(status.isNotBlank())
        require(executedPrice == null || executedPrice.signum() > 0)
    }
}

/** Write-capable boundary reserved for the T-Invest sandbox. Real accounts must never reach it. */
interface SandboxTradingPort {
    fun submit(request: SandboxOrderRequest): SandboxOrderReceipt

    /** Reads current state for an order submitted with its idempotency key. */
    fun state(account: Account, orderId: String): SandboxOrderReceipt {
        require(account.kind == AccountKind.SANDBOX_SHADOW)
        require(account.active)
        require(account.id != null)
        require(account.brokerAccountId.isNotBlank())
        require(orderId.isNotBlank())
        error("SANDBOX_ORDER_STATE_UNSUPPORTED")
    }
}
