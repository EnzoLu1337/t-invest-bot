package ru.enzolu.invest.domain.operation

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.requireNormalizedQuantity

enum class OperationType { BUY, SELL, COUPON, DIVIDEND, AMORTIZATION, REPAYMENT, BROKER_FEE, TAX, INPUT, OUTPUT, OTHER }

enum class OperationState { EXECUTED, CANCELED, PROGRESS }

/**
 * Broker operation. Commissions are separate BROKER_FEE operations linked to the trade
 * through [parentBrokerOpId]. [rawType] keeps the original broker type for types mapped to OTHER.
 */
data class Operation(
    val brokerOpId: String,
    val accountId: Long,
    val parentBrokerOpId: String?,
    val ts: Instant,
    val type: OperationType,
    val rawType: String,
    val state: OperationState,
    val instrumentUid: InstrumentUid?,
    val quantity: BigDecimal?,
    val price: Money?,
    /** Signed cash effect: negative for outflows (buys, fees, taxes). */
    val amount: Money,
    /** Optional broker evidence, not aliases for instrumentUid. Legacy rows have none. */
    val positionUid: String? = null,
    val assetUid: String? = null,
    val figi: String? = null,
    /** Raw broker kind, including derivatives and future wire values outside the instrument catalogue. */
    val instrumentKind: String? = null,
) {
    init {
        quantity?.let(::requireNormalizedQuantity)
    }
}
