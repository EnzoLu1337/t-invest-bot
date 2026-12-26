package ru.enzolu.invest.domain.digest

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCandidate

/** One short model statement tied to a bounded set of current facts. */
data class EvidenceStatement(val text: String, val evidence: List<String>)

data class WatchEntry(
    val instrumentRef: String,
    val reason: EvidenceStatement,
    val counterArgument: EvidenceStatement,
    val uncertainty: EvidenceStatement,
)

data class PriceLevels(
    val min: BigDecimal?, val max: BigDecimal?, val below: BigDecimal? = null, val above: BigDecimal? = null,
) {
    init {
        require((min == null) == (max == null))
        val levels = listOfNotNull(min, max, below, above)
        require(levels.isNotEmpty() && levels.all { it.signum() > 0 && it.scale() in 0..9 && it.precision() - it.scale() <= 15 })
        require(min == null || min <= requireNotNull(max))
        require(below == null || above == null || below < above)
        require(below == null || min == null || below < min)
        require(above == null || max == null || above > max)
    }
}

enum class DividendSignal { CUT, RAISED, CANCELLED }

/** Untrusted proposal. Prices, identity, lot size and constraints are resolved locally. */
data class TradeIdea(
    val accountRef: String, val instrumentRef: String, val side: TradeSide,
    val lots: Int, val maxBudgetRub: BigDecimal, val confidence: Confidence,
    val validUntil: LocalDate, val horizonDays: Int,
    val business: EvidenceStatement, val valuation: EvidenceStatement?,
    val reason: EvidenceStatement, val counterArgument: EvidenceStatement, val uncertainty: EvidenceStatement,
    val levels: PriceLevels? = null,
    val onEvent: DividendSignal? = null,
    val invalidateOn: DividendSignal? = null,
    val review: ReviewKind? = null,
) {
    val statements get() = listOfNotNull(business, valuation, reason, counterArgument, uncertainty)
}

/** A non-order portfolio action that still requires evidence and local review. */
data class ReviewDecision(
    val action: ReviewAction,
    val accountRef: String,
    val instrumentRef: String,
    val replacementInstrumentRef: String? = null,
    val reason: EvidenceStatement,
    val counterArgument: EvidenceStatement,
    val uncertainty: EvidenceStatement,
)

data class DecisionSet(
    val noMaterialChange: Boolean,
    val headline: List<EvidenceStatement>,
    val changes: List<EvidenceStatement>,
    val watch: List<WatchEntry>,
    val trades: List<TradeIdea> = emptyList(),
    val review: List<ReviewDecision> = emptyList(),
)

data class PolicyContext(
    val status: PolicyStatus,
    val allocation: Map<AssetClass, Band>,
    val maxDrawdownAlert: Ratio,
)

data class DecisionRequest(
    val facts: List<Fact>,
    val instrumentCodes: Map<String, String>,
    val policy: PolicyContext,
    val rechecked: Set<String> = emptySet(),
    val context: RecommendationContext = RecommendationContext(),
    val heldInstrumentRefs: Set<String> = emptySet(),
    val candidateInstrumentRefs: Set<String> = emptySet(),
    val screenedCandidates: List<ReviewCandidate> = emptyList(),
    /** Local prompt selection. Never serialized as a portfolio fact. */
    val portfolioReview: Boolean = false,
    /** Catalogue types for run-local held and admitted candidate aliases only. */
    val instrumentTypes: Map<String, InstrumentType> = emptyMap(),
    /** Held fixed-rate issue yield fact ID to the matching public curve fact ID. */
    val bondCurveRefs: Map<String, String> = emptyMap(),
) {
    init {
        require(heldInstrumentRefs.intersect(candidateInstrumentRefs).isEmpty())
        require(heldInstrumentRefs.all { it in instrumentCodes.keys })
        require(candidateInstrumentRefs.all { it in instrumentCodes.keys })
        require(rechecked.all { id ->
            val fact = facts.singleOrNull { it.id == id } ?: return@all false
            fact.accountRef == null && fact.instrumentRef == null && when (fact.source) {
                FactSource.CBR -> fact.metric == FactMetric.KEY_RATE || fact.metric == FactMetric.FX
                FactSource.MOEX_ISS -> fact.metric == FactMetric.INDEX_CLOSE
                else -> false
            }
        })
    }
}

/** Fixed, non-sensitive reasons shared by the archive, diagnostics and bot. */
enum class NoCommentary {
    DISABLED, DATA_OR_POLICY, INPUT_TOO_LARGE, PROVIDER_FAILED, INVALID_RESPONSE,
    TIMEOUT, NETWORK_ERROR, RATE_LIMITED, DAILY_LIMIT, LEDGER_UNAVAILABLE, SERVER_ERROR, HTTP_ERROR,
    RESPONSE_TOO_LARGE, INVALID_ENVELOPE, VALIDATION_FAILED,
}

sealed interface Commentary {
    data class Valid(val value: DecisionSet) : Commentary
    data class Absent(val reason: NoCommentary) : Commentary
}

const val DIGEST_PROMPT_VERSION = "digest-decisions-v10"
const val REVIEW_PROMPT_VERSION = "portfolio-review-v3"
