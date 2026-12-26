package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.TradeSide

enum class ShadowOrderStatus { PLANNED, FILLED, PARTIAL, REJECTED, UNKNOWN }

data class ShadowOrder(
    val idempotencyKey: String,
    val recommendationRunId: Long,
    val issuedDate: LocalDate,
    val accountId: Long,
    val instrumentUid: InstrumentUid,
    val side: TradeSide,
    val requestedLots: Long,
    val quantityUnits: BigDecimal,
    val limitPrice: BigDecimal,
    val referencePrice: BigDecimal,
    val createdAt: Instant,
    val status: ShadowOrderStatus = ShadowOrderStatus.PLANNED,
    val brokerOrderId: String? = null,
    val executedLots: Long = 0,
    val executedPrice: BigDecimal? = null,
    val receivedAt: Instant? = null,
    val bond: Boolean = false,
    /** Native submitted limit, separate from the archived RUB reference and RUB limit. */
    val submittedLimit: BigDecimal? = null,
    val submittedPriceType: SandboxPriceType? = null,
    val executedCurrency: String? = null,
) {
    init {
        require(idempotencyKey.isNotBlank())
        require(recommendationRunId > 0)
        require(accountId > 0)
        require(requestedLots > 0)
        require(quantityUnits.signum() > 0 && limitPrice.signum() > 0 && referencePrice.signum() > 0)
        require((submittedLimit == null) == (submittedPriceType == null))
        require(submittedLimit == null || submittedLimit.isExactSandboxPrice())
        require(executedLots in 0..requestedLots)
        require(executedPrice == null || executedPrice.signum() > 0)
        require((status == ShadowOrderStatus.PLANNED) == (brokerOrderId == null && receivedAt == null))
        require(executedPrice == null || receivedAt != null)
    }
}

interface ShadowOrderRepository {
    /** Returns false when idempotency key already exists. */
    fun insertPlanned(order: ShadowOrder): Boolean

    /** Returns false when key is absent or broker lot count differs from planned lots. */
    fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus): Boolean

    fun find(from: LocalDate, through: LocalDate): List<ShadowOrder>
}
