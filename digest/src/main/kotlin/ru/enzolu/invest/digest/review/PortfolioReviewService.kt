package ru.enzolu.invest.digest.review

import java.time.Clock
import java.time.Instant
import ru.enzolu.invest.domain.review.ReviewFailure
import ru.enzolu.invest.domain.review.ReviewTransport
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.digest.decision.DecisionValidator
import ru.enzolu.invest.digest.decision.assessTrades
import ru.enzolu.invest.digest.check.CheckSuggestion
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.forCheck
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.expandFactText
import ru.enzolu.invest.digest.render.formatValue
import ru.enzolu.invest.digest.run.DigestModelDiagnostics
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.DigestRunStatus
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.digest.REVIEW_PROMPT_VERSION
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DecisionResponseCapture
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.StoredReview
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAnalysis
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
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

    /** An alias is meaningful only for the run that created it, while the same accounts are active. */
    fun accountId(runId: Long, ref: String, active: Set<Long>): Long? {
        val input = cache[runId]?.input ?: return null
        if (input.accountRefsById.keys != active || input.sheet.accounts.none { it.ref == ref }) return null
        return input.accountRefsById.entries.singleOrNull { it.value == ref }?.key
    }

    /** Return the original identity, never an instrument resolved by ticker after the review. */
    fun checkSuggestion(runId: Long, accountRef: String, instrumentRef: String): CheckSuggestion? {
        val input = cache[runId]?.input ?: return null
        val sync = input.analyses[accountRef]?.sync ?: return null
        if (input.accountRefsById[sync.snapshot.accountId] != accountRef) return null
        val candidate = input.candidateBuyContexts[instrumentRef]
        val uid = input.instrumentUids[instrumentRef] ?: candidate?.binding?.uid ?: return null
        val instrument = if (candidate == null) {
            sync.instruments[uid]
        } else {
            candidate.takeIf {
                it.binding.accountRef == accountRef && it.binding.accountId == sync.snapshot.accountId &&
                    it.binding.uid == uid && it.binding.instrumentRef == instrumentRef
            }?.instrument
        } ?: return null
        if (instrument.uid != uid) return null
        return CheckSuggestion.from(instrument)
    }

    override fun latest(): PortfolioReviewReport? =
        listOfNotNull(lastReport, store.latestReviewReport()?.forDisplay()).maxByOrNull { it.runId }

    override fun read(runId: Long): PortfolioReviewReport? =
        lastReport?.takeIf { it.runId == runId } ?: store.reviewReport(runId)?.forDisplay()

    override fun canRetry(runId: Long): Boolean {
        val cached = cache[runId] ?: return false
        if (cached.input.sheet.date != clock.instant().moscowDate()) return false
        return latest()?.let {
            it.runId == runId && it.status == ReviewRunStatus.BLOCKED && it.blockedReason == "VALIDATION_FAILED"
        } == true
    }

    private fun expired(runId: Long) = PortfolioReviewReport(
        runId, clock.instant(), ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
        blockedReason = "REVIEW_INPUT_EXPIRED",
    )

    /** Only an explicit retry can use the prepared snapshot. Recheck admission under the date lock. */
    override fun retry(runId: Long): PortfolioReviewReport {
        val cached = cache[runId] ?: return expired(runId)
        val previous = read(runId) ?: return expired(runId)
        if (previous.status == ReviewRunStatus.SUCCEEDED) {
            return previous.copy(status = ReviewRunStatus.BLOCKED, blockedReason = "REVIEW_ALREADY_SUCCEEDED")
        }
        if (previous.status != ReviewRunStatus.BLOCKED || previous.blockedReason != "VALIDATION_FAILED") return expired(runId)
        return start(cached.request, cached.attempt + 1, runId)
    }

    override fun start(request: ReviewRequest): PortfolioReviewReport = start(request, 1)

    private fun start(request: ReviewRequest, attempt: Int, retryOf: Long? = null): PortfolioReviewReport {
        val now = clock.instant()
        val date = now.moscowDate()
        val report = store.tryWithDate(date) { locked ->
            val cached = retryOf?.let { id ->
                val latestId = locked.runs().filter { it.role == DigestRole.REVIEW }.maxOfOrNull { it.id }
                if (latestId != id || !canRetry(id)) return@tryWithDate expired(id)
                cache[id]?.input ?: return@tryWithDate expired(id)
            }
            val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, destination)
            var transport = ReviewTransport.NOT_REQUESTED
            var failure = ReviewFailure.REVIEW_FAILED
            var draftPolicy = false
            var preparedForFailure: DigestInput? = null
            var evidenceForFailure = ReviewResearchBundle(
                emptyList(), ReviewCoverage.UNAVAILABLE, emptyList(), request.includeMarketNews,
            )
            var candidateRowsForFailure = emptyList<ReviewCandidate>()
            try {
                val prepared = cached ?: prepare(request, build(now))
                preparedForFailure = prepared
                cache[run.id] = CachedReview(request, prepared, attempt)
                val evidence = researchProjector.collect(request, prepared)
                evidenceForFailure = evidence
                val candidateRows = candidateBuilder?.invoke(request, prepared) ?: candidates.build(request, prepared)
                candidateRowsForFailure = candidateRows
                fun blocked(reason: String): PortfolioReviewReport {
                    failure = ReviewFailure.REVIEW_PUBLICATION_FAILED
                    return publishBlocked(locked, run.id, prepared, evidence, candidateRows, reason, attempt)
                }
                val incomplete = incompleteReason(request, prepared)
                if (incomplete != null) return@tryWithDate blocked(incomplete)
                if (request.includeMarketNews && evidence.evidence.isEmpty()) {
                    return@tryWithDate blocked("Проверенные данные рынка и новостей недоступны")
                }
                val model = decide ?: return@tryWithDate blocked("ИИ-комментарий отключён")
                val admitted = candidateRows.filterNot { it.held }.map { it.accountRef to it.instrumentRef }.toSet()
                val modelInput = prepared.copy(
                    candidateBuyContexts = prepared.candidateBuyContexts.filterValues {
                        (it.binding.accountRef to it.binding.instrumentRef) in admitted
                    },
                    reviewCandidates = candidateRows.filterNot { it.held },
                )
                val modelRequest = modelInput.modelRequest(includeScreenedCandidates = request.includeCandidates)?.copy(portfolioReview = true)
                    ?: return@tryWithDate blocked("Данных или утверждённой политики недостаточно для ревью")
                draftPolicy = modelRequest.policy.status == ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT
                val raw = try { model.decide(modelRequest) } catch (_: Exception) {
                    Commentary.Absent(ru.enzolu.invest.domain.digest.NoCommentary.PROVIDER_FAILED)
                }
                transport = when (raw) {
                    is Commentary.Valid -> ReviewTransport.RECEIVED
                    is Commentary.Absent -> when (raw.reason) {
                        NoCommentary.DISABLED, NoCommentary.DATA_OR_POLICY, NoCommentary.INPUT_TOO_LARGE,
                        NoCommentary.DAILY_LIMIT, NoCommentary.LEDGER_UNAVAILABLE -> ReviewTransport.NOT_REQUESTED
                        NoCommentary.INVALID_RESPONSE, NoCommentary.RESPONSE_TOO_LARGE,
                        NoCommentary.INVALID_ENVELOPE -> ReviewTransport.INVALID_RESPONSE
                        NoCommentary.VALIDATION_FAILED -> ReviewTransport.RECEIVED
                        else -> ReviewTransport.UNAVAILABLE
                    }
                }
                failure = ReviewFailure.REVIEW_VALIDATION_FAILED
                val captured = (model as? DecisionResponseCapture)?.consumeLastResponse()
                val validation = (raw as? Commentary.Valid)?.let { DecisionValidator.validateDetailed(modelRequest, it.value) }
                val commentary = when (raw) {
                    is Commentary.Valid -> validation?.value?.let {
                        Commentary.Valid(it.copy(review = it.review.take(request.maxRecommendations)))
                    } ?: Commentary.Absent(ru.enzolu.invest.domain.digest.NoCommentary.VALIDATION_FAILED)
                    is Commentary.Absent -> raw
                }
                if (captured != null && commentary is Commentary.Absent) {
                    diagnostics?.record(commentary.reason, captured, clock.instant())
                }
                failure = ReviewFailure.REVIEW_HISTORY_FAILED
                val previous = history?.let {
                    (it.unsettled(prepared.sheet.date) + it.latest(prepared.instrumentUids.values.toSet(), prepared.sheet.date))
                        .distinctBy { item -> item.draft.uid }
                } ?: prepared.previousRecommendations
                failure = ReviewFailure.REVIEW_ASSESSMENT_FAILED
                val assessed = modelInput.copy(previousRecommendations = previous).assessTrades(modelRequest, commentary)
                failure = ReviewFailure.REVIEW_REPORT_FAILED
                val decisionRows = (commentary as? Commentary.Valid)?.value?.review.orEmpty()
                val report = PortfolioReviewReport(
                    run.id, prepared.sheet.capturedAt,
                    if (commentary is Commentary.Valid) ReviewRunStatus.SUCCEEDED else ReviewRunStatus.BLOCKED,
                    evidence.coverage, evidence.evidence, candidateRows.map { row ->
                        assessed.forCheck(row, decisionRows).copy(
                            buyAdmitted = row.instrumentRef in modelRequest.candidateInstrumentRefs,
                        )
                    }, decisionRows, assessed.recommendationConflicts + evidence.gaps,
                    (commentary as? Commentary.Absent)?.reason?.name,
                    marketNewsEnabled = request.includeMarketNews, attempt = attempt, validationFailure = validation?.failure,
                    analysis = (commentary as? Commentary.Valid)?.value?.let { ReviewAnalysis(it.headline, it.changes, it.watch) },
                    news = evidence.news, candidatesRequested = request.includeCandidates,
                    transport = transport,
                    draftPolicy = draftPolicy,
                    screenMessage = assessed.weeklyScreenMessage.takeIf { request.includeCandidates },
                    tradeAssessment = (commentary as? Commentary.Valid)?.let {
                        assessed.tradeAssessment(it.value) + assessed.observationCoverage(it.value, modelRequest)
                    },
                    reminders = assessed.reminders.map {
                        "${it.code} · ${RuFormat.date(it.validUntil)} · ${it.reason} ${it.counterArgument}"
                    },
                )
                val archive = DigestArchive(
                    facts = assessed.sheet,
                    promptVersion = REVIEW_PROMPT_VERSION,
                    commentary = commentary,
                    instrumentUids = assessed.instrumentUids,
                    recommendations = assessed.recommendations,
                    reminders = assessed.reminders,
                    tradeCloses = assessed.tradeCloses,
                    tradeTriggers = assessed.tradeTriggers,
                    tradeReviews = assessed.tradeReviews,
                    reviewReport = report.archiveState(),
                )
                val display = StoredReview(report, assessed.sheet.facts).forDisplay()
                failure = ReviewFailure.REVIEW_PUBLICATION_FAILED
                locked.publishReview(run.id, archive, clock.instant())
                display
            } catch (_: Exception) {
                val input = preparedForFailure
                val sheet = input?.sheet ?: ru.enzolu.invest.domain.digest.FactSheet(
                    now.moscowDate(), now, emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), null, false,
                )
                val failed = PortfolioReviewReport(
                    run.id, sheet.capturedAt, ReviewRunStatus.FAILED,
                    evidenceForFailure.coverage, evidenceForFailure.evidence, candidateRowsForFailure,
                    gaps = evidenceForFailure.gaps, draftPolicy = draftPolicy,
                    blockedReason = failure.name, attempt = attempt, marketNewsEnabled = request.includeMarketNews,
                    transport = transport, news = evidenceForFailure.news, candidatesRequested = request.includeCandidates,
                )
                locked.publishReview(run.id, DigestArchive(
                    facts = sheet,
                    promptVersion = REVIEW_PROMPT_VERSION,
                    commentary = Commentary.Absent(NoCommentary.SERVER_ERROR),
                    instrumentUids = input?.instrumentUids.orEmpty(),
                    reviewReport = failed.archiveState(),
                ), clock.instant())
                failed
            }
        } ?: PortfolioReviewReport(0L, now, ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE,
            blockedReason = "REVIEW_BUSY", attempt = attempt, marketNewsEnabled = request.includeMarketNews)
        if (report.runId > 0 && report.blockedReason != "REVIEW_INPUT_EXPIRED") {
            synchronized(this) {
                if (report.runId > (lastReport?.runId ?: 0L)) lastReport = report
            }
        }
        return report
    }

    private fun prepare(request: ReviewRequest, base: DigestInput): DigestInput {
        val scoped = scopeToAccounts(request, base)
        val selected = if (request.includeCandidates) scoped else scoped.copy(
            candidateBuyContexts = emptyMap(), reviewCandidates = emptyList(),
        )
        return if (request.includeMarketNews) research?.invoke(selected) ?: selected else selected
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
            reminders = input.reminders.filter { it.uid in uids },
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
            evidence.evidence, candidateRows, gaps = evidence.gaps, blockedReason = reason, attempt = attempt,
            transport = ReviewTransport.NOT_REQUESTED,
            screenMessage = input.weeklyScreenMessage.takeIf { evidence.candidatesRequested == true },
            marketNewsEnabled = evidence.marketNewsEnabled, news = evidence.news, candidatesRequested = evidence.candidatesRequested)
        val archive = DigestArchive(input.sheet, REVIEW_PROMPT_VERSION, Commentary.Absent(
            ru.enzolu.invest.domain.digest.NoCommentary.DATA_OR_POLICY,
        ), instrumentUids = input.instrumentUids, reviewReport = report.archiveState())
        locked.publishReview(runId, archive, clock.instant())
        return report
    }
}

/** Resolve only the cited values from this exact snapshot, without rewriting the audit record. */
internal fun StoredReview.forDisplay(): PortfolioReviewReport {
    if (report.status != ReviewRunStatus.SUCCEEDED) return report
    val byId = facts.associateBy { it.id }
    val outside = report.candidates.filterNot { it.held }.flatMap { it.evidence }
        .filter { it.source == ReviewEvidenceSource.CANDIDATE_SCREEN && it.coverage != ReviewCoverage.UNAVAILABLE }
        .groupBy { it.id }
    fun display(point: EvidenceStatement, account: String? = null) = point.copy(text = expandFactText(point) { id ->
        fun inScope(ref: String?) = account == null || ref == null || ref == account
        byId[id]?.takeIf { inScope(it.accountRef) }?.let(::formatValue)
            ?: outside[id]?.singleOrNull { inScope(it.accountRef) }?.candidateValue()
    })
    return report.copy(
        analysis = report.analysis?.let { analysis ->
            ReviewAnalysis(analysis.headline.map(::display), analysis.changes.map(::display),
                analysis.watch.map { it.copy(reason = display(it.reason),
                    counterArgument = display(it.counterArgument), uncertainty = display(it.uncertainty)) })
        },
        decisions = report.decisions.map {
            it.copy(reason = display(it.reason, it.accountRef),
                counterArgument = display(it.counterArgument, it.accountRef),
                uncertainty = display(it.uncertainty, it.accountRef))
        },
    )
}

// Only metrics projected by the weekly screen have a known unit outside the portfolio sheet.
internal fun ReviewEvidence.candidateValue(): String? = value?.let {
    when (metric) {
        "SCREEN_SCORE" -> RuFormat.quantity(it)
        "PE_RATIO" -> RuFormat.number(it, 2)
        "BOND_YIELD", "CURVE_YIELD", "DIVIDEND_YIELD" -> RuFormat.percentValue(it)
        "CLOSE_TO" -> RuFormat.number(it, 4) + " ₽"
        else -> null
    }
}
