package ru.enzolu.invest.digest.review

import java.time.Clock
import java.time.Instant
import ru.enzolu.invest.digest.decision.DecisionValidator
import ru.enzolu.invest.digest.decision.assessTrades
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.run.DigestModelDiagnostics
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.DigestRunStatus
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DecisionResponseCapture
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.time.moscowDate

/** Owner-triggered, read-only review orchestration. Telegram and HTTP adapters call this service. */
class PortfolioReviewService(
    private val clock: Clock,
    private val store: DigestRunStore,
    private val build: (Instant) -> DigestInput,
    private val decide: DecisionPort?,
    private val destination: String,
    private val research: ((DigestInput) -> DigestInput)? = null,
    private val history: RecommendationHistory? = null,
    private val diagnostics: DigestModelDiagnostics? = null,
    private val candidates: ReviewCandidateBuilder = ReviewCandidateBuilder(),
    private val researchProjector: ReviewResearch = ReviewResearch(),
) {
    @Volatile private var lastReport: PortfolioReviewReport? = null
    private val cache = java.util.concurrent.ConcurrentHashMap<Long, CachedReview>()

    private data class CachedReview(val request: ReviewRequest, val input: DigestInput, val attempt: Int)

    fun latest(): PortfolioReviewReport? = lastReport

    fun read(runId: Long): PortfolioReviewReport? = lastReport?.takeIf { it.runId == runId }

    /** Re-runs only the provider and local validation over the exact cached input of a prior attempt. */
    fun retry(runId: Long): PortfolioReviewReport {
        val cached = cache[runId] ?: return PortfolioReviewReport(
            runId, clock.instant(), ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
            blockedReason = "REVIEW_INPUT_EXPIRED",
        )
        val retryService = PortfolioReviewService(
            clock, store, { cached.input }, decide, destination, research = null, history = history,
            diagnostics = diagnostics, candidates = candidates, researchProjector = researchProjector,
        )
        val result = retryService.start(cached.request).copy(attempt = cached.attempt + 1)
        cache[result.runId] = cached.copy(attempt = cached.attempt + 1)
        lastReport = result
        return result
    }

    fun start(request: ReviewRequest): PortfolioReviewReport {
        val now = clock.instant()
        val date = now.moscowDate()
        val report = store.tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            try {
                val base = build(now)
                val prepared = prepare(request, base)
                cache[run.id] = CachedReview(request, prepared, 1)
                val evidence = researchProjector.collect(request, prepared)
                val candidateRows = candidates.build(request, prepared)
                val incomplete = incompleteReason(request, prepared)
                if (incomplete != null) {
                    return@tryWithDate publishBlocked(locked, run.id, prepared, evidence, candidateRows, incomplete)
                }
                if (request.includeMarketNews && evidence.coverage == ReviewCoverage.UNAVAILABLE) {
                    return@tryWithDate publishBlocked(locked, run.id, prepared, evidence, candidateRows,
                        "Проверенные данные рынка и новостей недоступны")
                }
                val model = decide ?: return@tryWithDate publishBlocked(
                    locked, run.id, prepared, evidence, candidateRows, "ИИ-комментарий отключён",
                )
                val modelRequest = prepared.modelRequest(includeScreenedCandidates = true)
                    ?: return@tryWithDate publishBlocked(locked, run.id, prepared, evidence, candidateRows,
                        "Данных или утверждённой политики недостаточно для ревью")
                val raw = try { model.decide(modelRequest) } catch (_: Exception) {
                    Commentary.Absent(ru.enzolu.invest.domain.digest.NoCommentary.PROVIDER_FAILED)
                }
                val captured = (model as? DecisionResponseCapture)?.consumeLastResponse()
                val commentary = when (raw) {
                    is Commentary.Valid -> DecisionValidator.validate(modelRequest, raw.value)?.let {
                        Commentary.Valid(it.copy(review = it.review.take(request.maxRecommendations)))
                    } ?: Commentary.Absent(ru.enzolu.invest.domain.digest.NoCommentary.VALIDATION_FAILED)
                    is Commentary.Absent -> raw
                }
                if (captured != null && commentary is Commentary.Absent) {
                    diagnostics?.record(commentary.reason, captured, clock.instant())
                }
                val assessed = prepared.copy(previousRecommendations = history?.let {
                    (it.unsettled(prepared.sheet.date) + it.latest(prepared.instrumentUids.values.toSet(), prepared.sheet.date))
                        .distinctBy { item -> item.draft.uid }
                } ?: prepared.previousRecommendations).assessTrades(modelRequest, commentary)
                val archive = DigestArchive(
                    facts = assessed.sheet,
                    promptVersion = DIGEST_PROMPT_VERSION,
                    commentary = commentary,
                    instrumentUids = assessed.instrumentUids,
                    recommendations = assessed.recommendations,
                    tradeCloses = assessed.tradeCloses,
                    tradeTriggers = assessed.tradeTriggers,
                    tradeReviews = assessed.tradeReviews,
                )
                locked.publishReview(run.id, archive)
                val decisionRows = (commentary as? Commentary.Valid)?.value?.review.orEmpty()
                PortfolioReviewReport(
                    run.id, prepared.sheet.capturedAt,
                    if (commentary is Commentary.Valid) ReviewRunStatus.SUCCEEDED else ReviewRunStatus.BLOCKED,
                    evidence.coverage, evidence.evidence, candidateRows, decisionRows, evidence.gaps,
                    (commentary as? Commentary.Absent)?.reason?.name,
                )
            } catch (error: Exception) {
                runCatching { locked.failBeforeRender(run.id, clock.instant()) }
                PortfolioReviewReport(run.id, now, ReviewRunStatus.FAILED, ReviewCoverage.UNAVAILABLE,
                    blockedReason = error::class.simpleName ?: "REVIEW_FAILED")
            }
        } ?: PortfolioReviewReport(0L, now, ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
            blockedReason = "REVIEW_BUSY")
        lastReport = report
        return report
    }

    private fun prepare(request: ReviewRequest, base: DigestInput): DigestInput {
        val withoutCandidates = if (request.includeCandidates) base else base.copy(candidateBuyContexts = emptyMap())
        return if (request.includeMarketNews) research?.invoke(withoutCandidates) ?: withoutCandidates else withoutCandidates
    }

    private fun incompleteReason(request: ReviewRequest, input: DigestInput): String? {
        if (input.sheet.issues.isNotEmpty()) return "Снимок портфеля неполный: ${input.sheet.issues.joinToString { it.name }}"
        val selected = input.sheet.accounts.filter { it.ref in request.accountRefs }
        if (request.accountRefs.isNotEmpty() && selected.size != request.accountRefs.size)
            return "Не найден выбранный счёт"
        if (selected.any { it.snapshotDate != input.sheet.date || it.issues.isNotEmpty() })
            return "Выбранный счёт не имеет свежего полного снимка"
        if (input.sheet.accounts.none { it.snapshotDate == input.sheet.date && it.issues.isEmpty() })
            return "Свежий полный снимок портфеля отсутствует"
        return null
    }

    private fun publishBlocked(
        locked: ru.enzolu.invest.domain.port.LockedDigestDate,
        runId: Long,
        input: DigestInput,
        evidence: ReviewResearchBundle,
        candidateRows: List<ru.enzolu.invest.domain.review.ReviewCandidate>,
        reason: String,
    ): PortfolioReviewReport {
        val archive = DigestArchive(input.sheet, DIGEST_PROMPT_VERSION, Commentary.Absent(
            ru.enzolu.invest.domain.digest.NoCommentary.DATA_OR_POLICY,
        ), instrumentUids = input.instrumentUids)
        locked.publishReview(runId, archive)
        return PortfolioReviewReport(runId, input.sheet.capturedAt, ReviewRunStatus.BLOCKED, evidence.coverage,
            evidence.evidence, candidateRows, gaps = evidence.gaps, blockedReason = reason)
    }
}
