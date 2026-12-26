package ru.enzolu.invest.domain.digest

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.review.ReviewArchiveState

enum class DigestRole { OFFICIAL, PREVIEW, REVIEW }

enum class DigestRunKind { MANUAL, SCHEDULED, STARTUP, REVIEW }
enum class DigestRunStatus { RUNNING, RENDERED, SENT, FAILED, DELIVERY_UNKNOWN, DELIVERY_FAILED }
enum class PartStatus { PENDING, IN_FLIGHT, SENT, UNKNOWN, FAILED }
enum class DeliveryFailure { REJECTED, EXPIRED, DESTINATION_CHANGED }

data class DigestRun(
    val id: Long,
    val date: LocalDate,
    val kind: DigestRunKind,
    val role: DigestRole,
    val status: DigestRunStatus,
    val startedAt: Instant,
    val firstAttemptAt: Instant?,
    val destination: String,
    val failure: DeliveryFailure?,
)

data class DigestPart(
    val ordinal: Int,
    val html: String,
    val status: PartStatus,
    val messageId: Long?,
    val notBefore: Instant?,
)

/** Local research result that may be reused by an ordinary preview after restart. */
data class ResearchReplay(
    val capturedAt: Instant,
    val inputFingerprint: String,
    val lines: List<String>,
    val verifiedFactIds: Set<String> = emptySet(),
    val withheldFactIds: Set<String> = emptySet(),
)

data class DigestArchive(
    val facts: FactSheet,
    val promptVersion: String?,
    val commentary: Commentary,
    val reviewed: Set<InstrumentUid> = emptySet(),
    val instrumentUids: Map<String, InstrumentUid> = emptyMap(),
    val recommendations: List<RecommendationDraft> = emptyList(),
    val tradeCloses: List<TradeClose> = emptyList(),
    val tradeTriggers: List<TradeTrigger> = emptyList(),
    val tradeReviews: List<TradeReview> = emptyList(),
    val researchReplay: ResearchReplay? = null,
    val reviewReport: ReviewArchiveState? = null,
    val reminders: List<RecommendationDraft> = emptyList(),
)

sealed interface SendOutcome {
    data class Accepted(val messageId: Long) : SendOutcome
    data class RetryAfter(val seconds: Long) : SendOutcome
    data object Rejected : SendOutcome
    data object Unknown : SendOutcome
}

sealed interface MarketSession {
    data class Trading(val mainEnd: Instant) : MarketSession
    data object Closed : MarketSession
    data object Unknown : MarketSession
}
