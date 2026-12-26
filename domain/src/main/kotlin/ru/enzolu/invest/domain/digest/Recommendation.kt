package ru.enzolu.invest.domain.digest

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.instrument.InstrumentUid

enum class Stance { POSITIVE, NEUTRAL, NEGATIVE }
enum class Advice { WATCH, HOLD, AVOID, CANCEL, BUY, SELL }

data class InvestmentThesis(
    val stance: Stance,
    val businessView: String,
    val valuationView: String?,
    val horizonDays: Int,
) {
    init {
        require(businessView.isNotBlank() && valuationView?.isBlank() != true)
        require(horizonDays > 0)
    }

    fun reviewBy(confirmed: LocalDate): LocalDate = confirmed.plusDays((horizonDays / 4).coerceIn(1, 90).toLong())
}

/** Immutable local assessment in RUB. Bond prices include accrued interest. */
data class TradeTerms(
    val ordinal: Int, val accountId: Long, val accountRef: String, val requestedLots: Int,
    val lots: Int, val lotSize: Int, val maxBudgetRub: BigDecimal, val amountRub: BigDecimal,
    val cashAfterRub: BigDecimal, val referenceRub: BigDecimal, val referenceAt: Instant,
    val benchmark: String, val benchmarkValue: BigDecimal, val confidence: Confidence, val draft: Boolean,
    val bond: Boolean,
    val levels: PriceLevels? = null,
    val onEvent: DividendSignal? = null,
    val invalidateOn: DividendSignal? = null,
    val bondQuote: BondQuoteBasis? = null,
) {
    init {
        require(!bond || (levels == null && onEvent == null && invalidateOn == null))
        require(onEvent == null || (levels?.min == null && onEvent != invalidateOn))
        require(ordinal in 4..6 && lots in 1..requestedLots && lotSize > 0)
        require(referenceRub.signum() > 0 && benchmarkValue.signum() > 0)
    }
}
data class RecommendationDraft(
    val uid: InstrumentUid,
    val code: String,
    val action: Advice,
    val thesis: InvestmentThesis,
    val validUntil: LocalDate,
    val evidence: List<String>,
    val reason: String,
    val counterArgument: String,
    val uncertainty: String,
    val blocks: Set<String> = emptySet(),
    val trade: TradeTerms? = null,
) {
    val isReviewWatch: Boolean
        get() = action == Advice.WATCH && trade == null && blocks == setOf("REVIEW_ACTION")

    init {
        require(listOf(code, reason, counterArgument, uncertainty).none(String::isBlank))
        require((trade != null) == (action in setOf(Advice.BUY, Advice.SELL) && blocks.isEmpty()))
        require(blocks.none(String::isBlank))
        require((blocks.isNotEmpty() || evidence.isNotEmpty()) && evidence.none(String::isBlank))
    }
}

enum class ReviewKind { UNCHANGED, MODIFIED, CANCELLED }

data class TradeReview(val issuedRunId: Long, val uid: InstrumentUid, val kind: ReviewKind,
    val reason: String, val evidence: List<String>)

data class ExecutedBuy(val accountId: Long, val uid: InstrumentUid, val at: Instant, val reason: String)

enum class CloseReason { EXECUTED, EXPIRED, INVALIDATED }

data class TradeTrigger(val issuedRunId: Long, val uid: InstrumentUid, val at: Instant)

data class TradeClose(
    val issuedRunId: Long, val uid: InstrumentUid, val at: Instant,
    val quantity: BigDecimal?, val averageRub: BigDecimal?,
    val reason: CloseReason = if (quantity == null) CloseReason.EXPIRED else CloseReason.EXECUTED,
) {
    init {
        require((quantity != null) == (reason == CloseReason.EXECUTED))
        require(quantity == null || quantity.signum() > 0)
        require(averageRub == null || (quantity != null && averageRub.signum() > 0))
    }
}

data class Recommendation(
    val draft: RecommendationDraft,
    val createdRunId: Long,
    val lastReviewedRunId: Long,
    val previousRunId: Long?,
    val version: Int,
    val reviewBy: LocalDate,
    val deliveredAt: Instant? = null,
    val triggeredAt: Instant? = null,
)
