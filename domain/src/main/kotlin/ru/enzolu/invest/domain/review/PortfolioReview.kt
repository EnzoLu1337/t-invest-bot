package ru.enzolu.invest.domain.review

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.digest.WatchEntry

/** Explicit read-only action categories returned by a portfolio review. */
enum class ReviewAction { HOLD, BUY, SELL, REBALANCE, REPLACE, WATCH }

/** The local status of a review input or output. */
enum class ReviewCoverage { VERIFIED, PARTIAL, UNAVAILABLE }

enum class ReviewRunStatus { RUNNING, SUCCEEDED, BLOCKED, FAILED }

/** Structured source classes that are safe to project into a provider request. */
enum class ReviewEvidenceSource { PORTFOLIO, MARKET, NEWS, CANDIDATE_SCREEN, ISSUER, POLICY }

data class ReviewRequest(
    val capturedAt: Instant,
    val accountRefs: Set<String> = emptySet(),
    val includeMarketNews: Boolean = true,
    val includeCandidates: Boolean = true,
    val candidateLimit: Int = 8,
    val maxRecommendations: Int = 6,
) {
    init {
        require(accountRefs.none(String::isBlank)) { "Account refs must not be blank" }
        require(accountRefs.size <= 8) { "At most eight account refs are allowed" }
        require(accountRefs.all { it.length <= 32 && it.matches(ACCOUNT_REF) }) {
            "Account refs must contain only bounded identifier characters"
        }
        require(candidateLimit in 0..30) { "Candidate limit must be between 0 and 30" }
        require(maxRecommendations in 1..12) { "Recommendation limit must be between 1 and 12" }
    }

    private companion object {
        val ACCOUNT_REF = Regex("[A-Za-z0-9._-]{1,32}")
    }
}

data class ReviewEvidence(
    val id: String,
    val source: ReviewEvidenceSource,
    val date: LocalDate,
    val accountRef: String? = null,
    val instrumentRef: String? = null,
    val metric: String,
    val value: BigDecimal? = null,
    val coverage: ReviewCoverage = ReviewCoverage.VERIFIED,
) {
    init {
        require(id.matches(Regex("F[0-9]{1,15}"))) { "Review evidence ID must be a fact ID" }
        require(metric.isNotBlank()) { "Review evidence metric must not be blank" }
        require(accountRef == null || accountRef.isNotBlank()) { "Account ref must not be blank" }
        require(instrumentRef == null || instrumentRef.isNotBlank()) { "Instrument ref must not be blank" }
    }
}

data class ReviewCandidate(
    val instrumentRef: String,
    val code: String,
    val accountRef: String,
    val held: Boolean,
    val evidence: List<ReviewEvidence>,
    val coverage: ReviewCoverage,
    val attributes: Map<String, String> = emptyMap(),
    val buyAdmitted: Boolean = false,
) {
    init {
        require(instrumentRef.isNotBlank()) { "Instrument ref must not be blank" }
        require(code.isNotBlank()) { "Instrument code must not be blank" }
        require(accountRef.isNotBlank()) { "Account ref must not be blank" }
        require(evidence.isNotEmpty()) { "Candidate evidence must not be empty" }
        require(evidence.all { it.accountRef == null || it.accountRef == accountRef }) {
            "Candidate evidence must stay within one account"
        }
        require(evidence.all { it.instrumentRef == null || it.instrumentRef == instrumentRef }) {
            "Candidate evidence must stay within one instrument"
        }
        require(attributes.size <= 24) { "Candidate attributes must be bounded" }
        require(attributes.keys.all { it.isNotBlank() && it.length <= 64 }) { "Candidate attribute keys must be bounded" }
        require(attributes.values.all { it.length <= 256 }) { "Candidate attribute values must be bounded" }
    }
}

data class ReplacementLink(
    val outgoingInstrumentRef: String,
    val incomingInstrumentRef: String,
    val accountRef: String,
) {
    init {
        require(outgoingInstrumentRef.isNotBlank() && incomingInstrumentRef.isNotBlank())
        require(outgoingInstrumentRef != incomingInstrumentRef)
        require(accountRef.isNotBlank())
    }
}

/** Only application-owned values may be persisted or shown in review diagnostics. */
data class ValidationFailure(val code: String, val section: String, val ordinal: Int? = null) {
    init {
        require(code in codes && section in sections)
        require(ordinal == null || ordinal in 1..6)
    }

    private companion object {
        val sections = setOf("input", "headline", "changes", "watch", "trades", "review")
        val codes = setOf(
            "DUPLICATE_FACT", "INVALID_CODES", "HEADLINE_COUNT", "ITEM_COUNT", "INCONSISTENT_CHANGE",
            "NO_BASELINE", "DUPLICATE_TEXT", "STABILITY_CLAIM", "BASELINE_CLAIM", "UNKNOWN_INSTRUMENT",
            "DUPLICATE_INSTRUMENT", "CHANGE_EVIDENCE", "CROSS_ACCOUNT", "INVALID_REPLACEMENT",
            "UNADMITTED_ACTION", "UNAVAILABLE_CANDIDATE", "EVIDENCE_COUNT", "UNKNOWN_FACT", "WRONG_INSTRUMENT",
            "INVALID_TEXT", "UNCITED_REFERENCE", "INVALID_REFERENCE", "UNSUPPORTED_NUMBER", "MISSING_PROSE",
        )
    }
}

/** The validated non-trading portion of commentary.decision. No draft or trade terms. */
data class ReviewAnalysis(
    val headline: List<EvidenceStatement>,
    val changes: List<EvidenceStatement>,
    val watch: List<WatchEntry>,
)

enum class FeedState(val label: String) {
    RECENT("есть свежие заголовки"), PARTIAL("получена частично"), EMPTY("нет заголовков"),
    STALE("нет свежих заголовков"), INVALID("некорректные данные"), UNAVAILABLE("недоступна"),
}

enum class ReviewTransport(val label: String) {
    NOT_REQUESTED("Запрос к ИИ не отправлялся"),
    RECEIVED("Ответ ИИ получен"),
    INVALID_RESPONSE("Ответ ИИ получен в неподходящем формате"),
    UNAVAILABLE("Не удалось получить ответ ИИ"),
    UNKNOWN("Нет сведений о запросе к ИИ"),
}

data class ReviewNews(val exchange: FeedState, val centralBank: FeedState)

/** Ephemeral UI actions contain no broker identifiers or user-supplied trade terms. */
data class ReviewCheckOption(val token: String, val decisionId: Int, val leg: String?, val label: String)

data class PortfolioReviewReport(
    val runId: Long,
    val capturedAt: Instant,
    val status: ReviewRunStatus,
    val coverage: ReviewCoverage,
    val evidence: List<ReviewEvidence> = emptyList(),
    val candidates: List<ReviewCandidate> = emptyList(),
    val decisions: List<ReviewDecision> = emptyList(),
    val gaps: List<String> = emptyList(),
    val blockedReason: String? = null,
    val attempt: Int = 1,
    val validationFailure: ValidationFailure? = null,
    val marketNewsEnabled: Boolean = true,
    val draftPolicy: Boolean = false,
    val analysis: ReviewAnalysis? = null,
    val news: ReviewNews? = null,
    val candidatesRequested: Boolean? = null,
    /** Recomputed per HTTP request. Never persisted as a promise of availability. */
    val retryAvailable: Boolean = false,
    val transport: ReviewTransport = ReviewTransport.UNKNOWN,
    val reminders: List<String> = emptyList(),
    val screenMessage: String? = null,
    /** Local assessment only. Null means the archive did not record one. */
    val tradeAssessment: List<String>? = null,
    val checkOptions: List<ReviewCheckOption> = emptyList(),
) {
    val display: ReviewDisplay get() = describeReview()
}

/** Durable representation embedded in a review archive. */
data class ReviewArchiveState(
    val runId: Long,
    val capturedAt: Instant,
    val status: ReviewRunStatus,
    val coverage: ReviewCoverage,
    val evidence: List<ReviewEvidence> = emptyList(),
    val candidates: List<ReviewCandidate> = emptyList(),
    val decisions: List<ru.enzolu.invest.domain.digest.ReviewDecision> = emptyList(),
    val gaps: List<String> = emptyList(),
    val blockedReason: String? = null,
    val attempt: Int = 1,
    val validationFailure: ValidationFailure? = null,
    val marketNewsEnabled: Boolean = true,
    val draftPolicy: Boolean = false,
    val analysis: ReviewAnalysis? = null,
    val news: ReviewNews? = null,
    val candidatesRequested: Boolean? = null,
    val transport: ReviewTransport = ReviewTransport.UNKNOWN,
    val reminders: List<String> = emptyList(),
    val screenMessage: String? = null,
    /** Local assessment only. Null means the archive did not record one. */
    val tradeAssessment: List<String>? = null,
) {
    fun report() = PortfolioReviewReport(
        runId, capturedAt, status, coverage, evidence, candidates, decisions, gaps, blockedReason, attempt, validationFailure, marketNewsEnabled, draftPolicy, analysis, news, candidatesRequested, transport = transport, reminders = reminders,
        screenMessage = screenMessage, tradeAssessment = tradeAssessment,
    )
}

fun PortfolioReviewReport.archiveState() = ReviewArchiveState(
    runId, capturedAt, status, coverage, evidence, candidates, decisions, gaps, blockedReason, attempt, validationFailure, marketNewsEnabled, draftPolicy, analysis, news, candidatesRequested, transport = transport, reminders = reminders,
    screenMessage = screenMessage, tradeAssessment = tradeAssessment,
)
