package ru.enzolu.invest.digest.review

import java.time.Clock
import java.time.Instant
import ru.enzolu.invest.digest.decision.DecisionValidator
import ru.enzolu.invest.digest.decision.assessTrades
import ru.enzolu.invest.digest.decision.adaptReviewDecisions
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
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.archiveState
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
    private val candidateBuilder: ((ReviewRequest, DigestInput) -> List<ReviewCandidate>)? = null,
) : PortfolioReviewSource {
    @Volatile private var lastReport: PortfolioReviewReport? = null
    private val cache = java.util.concurrent.ConcurrentHashMap<Long, CachedReview>()

    private data class CachedReview(val request: ReviewRequest, val input: DigestInput, val attempt: Int)

    override fun latest(): PortfolioReviewReport? = lastReport ?: store.latestReviewReport()

    override fun read(runId: Long): PortfolioReviewReport? = lastReport?.takeIf { it.runId == runId } ?: store.reviewReport(runId)

    /** Re-runs only the provider and local validation over the exact cached input of a prior attempt. */
    override fun retry(runId: Long): PortfolioReviewReport {
        val cached = cache[runId] ?: return PortfolioReviewReport(
            runId, clock.instant(), ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
            blockedReason = "REVIEW_INPUT_EXPIRED",
        )
        val previous = read(runId)
        if (previous?.status == ReviewRunStatus.SUCCEEDED) {
            return previous.copy(status = ReviewRunStatus.BLOCKED, blockedReason = "REVIEW_ALREADY_SUCCEEDED")
        }
        val retryService = PortfolioReviewService(
            clock, store, { cached.input }, decide, destination, research = null, history = history,
            diagnostics = diagnostics, candidates = candidates, researchProjector = researchProjector,
            candidateBuilder = candidateBuilder,
        )
        val result = retryService.start(cached.request, cached.attempt + 1)
        cache[result.runId] = cached.copy(attempt = cached.attempt + 1)
        lastReport = result
        return result
    }

    override fun start(request: ReviewRequest): PortfolioReviewReport = start(request, 1)

    private fun start(request: ReviewRequest, attempt: Int): PortfolioReviewReport {
        val now = clock.instant()
        val date = now.moscowDate()
        val report = store.tryWithDate(date) { locked ->
            val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            var preparedForFailure: DigestInput? = null
            var evidenceForFailure = ReviewResearchBundle(
                emptyList(), ReviewCoverage.UNAVAILABLE, listOf("Проверенные исследовательские факты отсутствуют"),
            )
            var candidateRowsForFailure = emptyList<ReviewCandidate>()
            try {
                val base = build(now)
                val prepared = prepare(request, base)
                preparedForFailure = prepared
                cache[run.id] = CachedReview(request, prepared, attempt)
                val evidence = researchProjector.collect(request, prepared)
                evidenceForFailure = evidence
                val candidateRows = candidateBuilder?.invoke(request, prepared) ?: candidates.build(request, prepared)
                candidateRowsForFailure = candidateRows
                val incomplete = incompleteReason(request, prepared)
                if (incomplete != null) {
                    return@tryWithDate publishBlocked(locked, run.id, prepared, evidence, candidateRows, incomplete, attempt)
                }
                if (request.includeMarketNews && evidence.coverage == ReviewCoverage.UNAVAILABLE) {
                    return@tryWithDate publishBlocked(locked, run.id, prepared, evidence, candidateRows,
                        "Проверенные данные рынка и новостей недоступны", attempt)
                }
                val model = decide ?: return@tryWithDate publishBlocked(
                    locked, run.id, prepared, evidence, candidateRows, "ИИ-комментарий отключён", attempt,
                )
                val modelRequest = prepared.modelRequest(includeScreenedCandidates = true)
                    ?: return@tryWithDate publishBlocked(locked, run.id, prepared, evidence, candidateRows,
                        "Данных или утверждённой политики недостаточно для ревью", attempt)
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
                val decisionRows = (commentary as? Commentary.Valid)?.value?.review.orEmpty()
                val adaptedReviewDrafts = if (commentary is Commentary.Valid) {
                    prepared.adaptReviewDecisions(modelRequest, decisionRows)
                } else emptyList()
                val persisted = assessed.copy(
                    recommendations = (assessed.recommendations + adaptedReviewDrafts)
                        .distinctBy { it.uid to it.action },
                )
                val report = PortfolioReviewReport(
                    run.id, prepared.sheet.capturedAt,
                    if (commentary is Commentary.Valid) ReviewRunStatus.SUCCEEDED else ReviewRunStatus.BLOCKED,
                    evidence.coverage, evidence.evidence, candidateRows, decisionRows, evidence.gaps,
                    (commentary as? Commentary.Absent)?.reason?.name,
                    attempt = attempt,
                )
                val archive = DigestArchive(
                    facts = assessed.sheet,
                    promptVersion = DIGEST_PROMPT_VERSION,
                    commentary = commentary,
                    instrumentUids = persisted.instrumentUids,
                    recommendations = persisted.recommendations,
                    tradeCloses = persisted.tradeCloses,
                    tradeTriggers = persisted.tradeTriggers,
                    tradeReviews = persisted.tradeReviews,
                    reviewReport = report.archiveState(),
                )
                locked.publishReview(run.id, archive)
                report
            } catch (error: Exception) {
                val reason = error::class.simpleName ?: "REVIEW_FAILED"
                val failureInput = preparedForFailure
                if (failureInput == null) {
                    runCatching { locked.failBeforeRender(run.id, clock.instant()) }
                } else {
                    val failed = PortfolioReviewReport(
                        run.id, failureInput.sheet.capturedAt, ReviewRunStatus.FAILED,
                        evidenceForFailure.coverage, evidenceForFailure.evidence, candidateRowsForFailure,
                        gaps = evidenceForFailure.gaps + "Локальная подготовка ревью завершилась ошибкой",
                        blockedReason = reason, attempt = attempt,
                    )
                    locked.publishReview(run.id, DigestArchive(
                        facts = failureInput.sheet,
                        promptVersion = DIGEST_PROMPT_VERSION,
                        commentary = Commentary.Absent(ru.enzolu.invest.domain.digest.NoCommentary.SERVER_ERROR),
                        instrumentUids = failureInput.instrumentUids,
                        reviewReport = failed.archiveState(),
                    ))
                    return@tryWithDate failed
                }
                PortfolioReviewReport(run.id, now, ReviewRunStatus.FAILED, ReviewCoverage.UNAVAILABLE,
                    blockedReason = reason)
            }
        } ?: PortfolioReviewReport(0L, now, ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
            blockedReason = "REVIEW_BUSY")
        lastReport = report
        return report
    }

    private fun prepare(request: ReviewRequest, base: DigestInput): DigestInput {
        val scoped = scopeToAccounts(request, base)
        val withoutCandidates = if (request.includeCandidates) scoped else scoped.copy(candidateBuyContexts = emptyMap())
        return if (request.includeMarketNews) research?.invoke(withoutCandidates) ?: withoutCandidates else withoutCandidates
    }

    private fun scopeToAccounts(request: ReviewRequest, input: DigestInput): DigestInput {
        if (request.accountRefs.isEmpty()) return input
        val allowedAccounts = request.accountRefs
        val candidateContexts = input.candidateBuyContexts.filterValues { it.binding.accountRef in allowedAccounts }
        val reviewCandidates = input.reviewCandidates.filter { it.accountRef in allowedAccounts }
        val heldRefs = input.sheet.accounts.filter { it.ref in allowedAccounts }
            .flatMap { account -> account.holdings.mapNotNull { it.instrumentRef } }
        val allowedInstrumentRefs = (heldRefs + candidateContexts.values.map { it.binding.instrumentRef } +
            reviewCandidates.map { it.instrumentRef }).toSet()
        val facts = input.sheet.facts.filter { fact ->
            (fact.accountRef == null || fact.accountRef in allowedAccounts) &&
                (fact.instrumentRef == null || fact.instrumentRef in allowedInstrumentRefs)
        }
        val factIds = facts.mapTo(mutableSetOf()) { it.id }
        val accounts = input.sheet.accounts.filter { it.ref in allowedAccounts }.map { account ->
            account.copy(
                factIds = account.factIds.filter(factIds::contains),
                holdings = account.holdings.map { holding -> holding.copy(factIds = holding.factIds.filter(factIds::contains)) },
            )
        }
        val instruments = input.sheet.instruments.filter { instrument ->
            instrument.ref in allowedInstrumentRefs || facts.any { it.instrumentRef == instrument.ref }
        }
        val sheet = input.sheet.copy(
            accounts = accounts,
            instruments = instruments,
            facts = facts,
            corporate = input.sheet.corporate?.filter { it.accountRef in allowedAccounts },
        )
        val instrumentUids = input.instrumentUids.filterKeys { it in allowedInstrumentRefs }
        val uids = instrumentUids.values.toSet()
        val sandbox = input.sandboxContext.copy(
            total = null,
            cash = null,
            positions = input.sandboxContext.positions.filter { it.instrumentRef in allowedInstrumentRefs },
            executions = input.sandboxContext.executions.filter { it.instrumentRef in allowedInstrumentRefs },
        )
        return input.copy(
            sheet = sheet,
            analyses = input.analyses.filterKeys(allowedAccounts::contains),
            instrumentUids = instrumentUids,
            previousRecommendations = input.previousRecommendations.filter { it.draft.uid in uids },
            recommendations = input.recommendations.filter { it.uid in uids },
            tradeCloses = input.tradeCloses.filter { it.uid in uids },
            tradeTriggers = input.tradeTriggers.filter { it.uid in uids },
            tradeSessions = input.tradeSessions.filterKeys(uids::contains),
            tradeReviews = input.tradeReviews.filter { it.uid in uids },
            executedBuys = input.executedBuys.filter { it.uid in uids },
            sandboxContext = sandbox,
            candidateBuyContexts = candidateContexts,
            reviewCandidates = reviewCandidates,
        )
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
        attempt: Int,
    ): PortfolioReviewReport {
        val report = PortfolioReviewReport(runId, input.sheet.capturedAt, ReviewRunStatus.BLOCKED, evidence.coverage,
            evidence.evidence, candidateRows, gaps = evidence.gaps, blockedReason = reason, attempt = attempt)
        val archive = DigestArchive(input.sheet, DIGEST_PROMPT_VERSION, Commentary.Absent(
            ru.enzolu.invest.domain.digest.NoCommentary.DATA_OR_POLICY,
        ), instrumentUids = input.instrumentUids, reviewReport = report.archiveState())
        locked.publishReview(runId, archive)
        return report
    }
}
