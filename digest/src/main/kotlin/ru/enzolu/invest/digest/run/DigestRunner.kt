package ru.enzolu.invest.digest.run

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.HexFormat
import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.decision.DecisionValidator
import ru.enzolu.invest.digest.decision.assessTrades
import ru.enzolu.invest.digest.decision.loadSessions
import ru.enzolu.invest.digest.decision.loadDividendSignals
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.DigestResearch
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.render.skippedCommentaryText
import ru.enzolu.invest.digest.review.ReviewCandidateBuilder
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
import ru.enzolu.invest.domain.digest.DeliveryFailure
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestPart
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRun
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.DigestRunStatus
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.PartStatus
import ru.enzolu.invest.domain.digest.ResearchReplay
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DecisionResponseCapture
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.LockedDigestDate
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.digest.review.PortfolioReviewService

sealed interface RunReply {
    data object Delivered : RunReply
    data object Skipped : RunReply
    data object Busy : RunReply
    data object Duplicate : RunReply
    data object ManualCap : RunReply
    data object Waiting : RunReply
    data object InternalFailure : RunReply
    data class DeliveryUnknown(val date: LocalDate) : RunReply
    data class DeliveryFailed(val date: LocalDate, val reason: DeliveryFailure) : RunReply
}

/** Admission retries are separate from recovery of an already stored delivery. */
data class AutomaticAttempt(val reply: RunReply, val retryAdmission: Boolean = false)

/** Coordinates durable admission, deterministic rendering, and one-at-a-time delivery. */
class DigestRunner(
    private val clock: Clock,
    private val store: DigestRunStore,
    private val calendar: TradingCalendar,
    private val build: (Instant) -> DigestInput,
    private val decide: DecisionPort?,
    private val render: (DigestInput, DigestRole, Commentary) -> List<String>,
    private val sender: DigestSender,
    private val manualCap: Int = DigestTiming.DEFAULT_MANUAL_CAP,
    private val research: ((DigestInput) -> DigestInput)? = null,
    private val history: ru.enzolu.invest.domain.port.RecommendationHistory? = null,
    private val bars: ru.enzolu.invest.domain.port.MarketBarRepository? = null,
    private val events: ru.enzolu.invest.domain.port.CorporateEventsRepository? = null,
    private val diagnostics: DigestModelDiagnostics? = null,
    private val reviewService: PortfolioReviewService? = null,
) {
    init { require(manualCap >= 0) { "Manual digest cap must be non-negative" } }

    fun manual(requestKey: String): RunReply = manual(requestKey, test = false)

    fun fresh(requestKey: String): RunReply = manual(requestKey, test = false, fresh = true)

    fun testPreview(requestKey: String): RunReply = manual(requestKey, test = true)

    fun review(request: ReviewRequest): PortfolioReviewReport =
        requireNotNull(reviewService) { "Portfolio review is not configured" }.start(request)

    fun latestReview(): PortfolioReviewReport? = reviewService?.latest()

    fun portfolioReviewService(): PortfolioReviewService =
        requireNotNull(reviewService) { "Portfolio review is not configured" }

    private fun manual(requestKey: String, test: Boolean, fresh: Boolean = false): RunReply {
        val admissionAt = clock.instant()
        val date = admissionAt.moscowDate()
        return withDate(date) { locked ->
            reconcileBeforeAdmission(locked, admissionAt)
            val receipt = manualReceipt(sender.destination, requestKey)
            if (!locked.claimManualRequest(receipt)) return@withDate RunReply.Duplicate

            val runs = locked.runs()
            // An explicit test builds a new preview. Never let it resume any saved delivery.
            if (test && runs.any { it.status == DigestRunStatus.RENDERED }) return@withDate RunReply.Waiting
            val official = runs.firstOrNull { it.role == DigestRole.OFFICIAL && it.status.reservesOfficialSlot() }
            if (official != null && official.status != DigestRunStatus.SENT) {
                if (official.status == DigestRunStatus.RUNNING) return@withDate RunReply.Skipped
                return@withDate deliveryReply(locked, official)
            }

            val pendingManual = runs.firstOrNull {
                it.kind == DigestRunKind.MANUAL && (it.status == DigestRunStatus.RENDERED ||
                    (it.status == DigestRunStatus.DELIVERY_UNKNOWN && !(test && it.role == DigestRole.PREVIEW)))
            }
            if (pendingManual != null) return@withDate deliveryReply(locked, pendingManual)
            val buildingManual = runs.firstOrNull { it.kind == DigestRunKind.MANUAL && it.status == DigestRunStatus.RUNNING }
            if (buildingManual != null) return@withDate RunReply.Skipped

            if (manualCap > 0 && runs.count { it.kind == DigestRunKind.MANUAL } >= manualCap)
                return@withDate RunReply.ManualCap

            val officialAlreadySent = runs.any { it.role == DigestRole.OFFICIAL && it.status == DigestRunStatus.SENT }
            val role = if (!test && !officialAlreadySent && officialEligibleFor(admissionAt)) DigestRole.OFFICIAL else DigestRole.PREVIEW
            startAndDeliver(locked, DigestRunKind.MANUAL, role, admissionAt, test, fresh)
        }
    }

    fun automatic(kind: DigestRunKind): RunReply = automaticAttempt(kind).reply

    fun automaticAttempt(kind: DigestRunKind): AutomaticAttempt {
        require(kind == DigestRunKind.SCHEDULED || kind == DigestRunKind.STARTUP) {
            "Automatic trigger must be SCHEDULED or STARTUP"
        }
        val admissionAt = clock.instant()
        val date = admissionAt.moscowDate()
        if (!DigestTiming.inOfficialWindow(admissionAt)) return AutomaticAttempt(RunReply.Skipped)
        if (kind == DigestRunKind.STARTUP) recover()
        return store.tryWithDate(date) { locked ->
            reconcileBeforeAdmission(locked, admissionAt)
            val official = locked.runs().filter { it.role == DigestRole.OFFICIAL }
            val existing = official.firstOrNull { it.status.reservesOfficialSlot() }
            if (existing != null) return@tryWithDate AutomaticAttempt(deliveryReply(locked, existing))
            // Even FAILED may have consumed the model call before rendering failed.
            if (official.isNotEmpty()) return@tryWithDate AutomaticAttempt(RunReply.Skipped)
            val session = calendar.session(date)
            val now = clock.instant()
            if (now.moscowDate() != date || !DigestTiming.officialEligible(now, session)) {
                return@tryWithDate AutomaticAttempt(RunReply.Skipped, retryAdmission = session == MarketSession.Unknown)
            }
            AutomaticAttempt(startAndDeliver(locked, kind, DigestRole.OFFICIAL, now))
        } ?: AutomaticAttempt(RunReply.Busy, retryAdmission = true)
    }

    fun recover() {
        store.recoveryDates().sorted().forEach { date ->
            val now = clock.instant()
            store.tryWithDate(date) { locked ->
                reconcileBeforeAdmission(locked, now)
                locked.runs().filter { it.status == DigestRunStatus.RENDERED }.forEach { run ->
                    deliver(locked, run)
                }
                locked.runs().filter { it.status == DigestRunStatus.RUNNING && DigestTiming.runningExpired(now, it.startedAt) }
                    .forEach { run -> locked.failBeforeRender(run.id, now) }
            }
        }
    }

    // Admission serializes runs for a Moscow date. Keep only the last ordinary preview in memory.
    @Volatile private var preview: DigestInput? = null

    private fun prepare(base: DigestInput, role: DigestRole, test: Boolean, fresh: Boolean, date: LockedDigestDate): DigestInput {
        val scan = research ?: return if (test) base.copy(testPreview = true) else base
        if (test) return scan(base).copy(testPreview = true)
        if (role == DigestRole.OFFICIAL) {
            preview = null
            return scan(base)
        }
        val prior = preview ?: date.researchReplay()?.let { replay -> replayInput(base, replay) }
        if (!fresh && prior != null && prior.sheet.capturedAt <= base.sheet.capturedAt &&
            prior.sheet.copy(capturedAt = base.sheet.capturedAt) == base.sheet &&
            prior.instrumentUids == base.instrumentUids && prior.policy == base.policy
        ) {
            return base.copy(research = prior.research, reusedResearchAt = prior.sheet.capturedAt)
        }
        return scan(base).also { preview = it }
    }

    /** Screen-only aliases are advisory. Do not alter admission, displace portfolio facts or start a second call. */
    private fun DigestInput.officialRequest(model: DecisionPort): DecisionRequest? {
        val base = modelRequest() ?: return null
        if (reviewCandidates.isEmpty()) return base
        val factIds = base.facts.mapTo(mutableSetOf()) { it.id }
        val screen = ReviewCandidateBuilder().build(ReviewRequest(sheet.capturedAt), this)
            .filter { row ->
                !row.held && row.instrumentRef !in base.instrumentCodes && row.instrumentRef.matches(SCREEN_ALIAS) &&
                    row.code.matches(SCREEN_CODE) && row.coverage != ReviewCoverage.UNAVAILABLE &&
                    row.evidence.all {
                        it.date <= sheet.date && it.id !in factIds && it.accountRef == row.accountRef &&
                            it.instrumentRef == row.instrumentRef && it.coverage != ReviewCoverage.UNAVAILABLE
                    }
            }
        if (screen.isEmpty()) return base
        val aliases = screen.associate { it.instrumentRef to it.code }
        if (screen.any { aliases[it.instrumentRef] != it.code }) return base
        val expanded = base.copy(screenedCandidates = screen, instrumentCodes = base.instrumentCodes + aliases)
        return expanded.takeIf(model::canIncludeScreen) ?: base
    }

    private fun startAndDeliver(
        date: LockedDigestDate,
        kind: DigestRunKind,
        role: DigestRole,
        now: Instant,
        test: Boolean = false,
        fresh: Boolean = false,
    ): RunReply {
        val run = date.start(kind, role, now, sender.destination)
        val input: DigestInput
        val commentary: Commentary
        val parts: List<String>
        val archive: DigestArchive
        try {
            val prepared = prepare(build(now), role, test, fresh, date)
            val previous = if (history == null) prepared.previousRecommendations else {
                val trades = history.officialUnsettled(prepared.sheet.date)
                val held = history.officialLatest(prepared.instrumentUids.values.toSet(), prepared.sheet.date)
                (held + trades).distinctBy { it.draft.uid }
            }
            val model = decide.takeUnless { test }
            val request = model?.let {
                if (role == DigestRole.OFFICIAL) prepared.officialRequest(it) else prepared.modelRequest()
            }
            val started = System.nanoTime()
            commentary = when {
                model == null -> Commentary.Absent(NoCommentary.DISABLED)
                request == null -> Commentary.Absent(NoCommentary.DATA_OR_POLICY)
                else -> try {
                    when (val result = model.decide(request)) {
                        is Commentary.Absent -> result
                        is Commentary.Valid -> DecisionValidator.validate(request, result.value)
                            ?.let(Commentary::Valid) ?: Commentary.Absent(NoCommentary.VALIDATION_FAILED)
                    }
                } catch (_: Exception) {
                    Commentary.Absent(NoCommentary.PROVIDER_FAILED)
                }
            }
            if (model != null) {
                val response = if (request == null) skippedCommentaryText(prepared.sheet.issues)
                    else (model as? DecisionResponseCapture)?.consumeLastResponse()
                if (!response.isNullOrBlank() && commentary is Commentary.Absent) {
                    diagnostics?.record(commentary.reason, response, clock.instant())
                } else {
                    diagnostics?.clear()
                }
            }
            if (request != null && commentary is Commentary.Absent) {
                val elapsedMs = (System.nanoTime() - started) / 1_000_000
                logger.warn("Digest commentary unavailable: reason={} elapsedMs={}", commentary.reason.name, elapsedMs)
            }
            val buyUids = (commentary as? Commentary.Valid)?.value?.trades.orEmpty()
                .filter { it.side == ru.enzolu.invest.domain.policy.TradeSide.BUY }
                .mapNotNull { prepared.instrumentUids[it.instrumentRef] ?: prepared.candidateBuyContexts[it.instrumentRef]?.binding?.uid }
                .toSet()
            val buys = history?.officialExecutedBuys(buyUids, prepared.sheet.date) ?: prepared.executedBuys
            input = prepared.copy(previousRecommendations = previous, executedBuys = buys).loadSessions(bars)
                .loadDividendSignals(events, commentary).assessTrades(request, commentary)
                .copy(observationRequest = request.takeIf { role == DigestRole.OFFICIAL && commentary is Commentary.Valid })
            parts = render(input, role, commentary)
            require(parts.isNotEmpty()) { "Digest renderer returned no parts" }
            archive = DigestArchive(input.sheet, DIGEST_PROMPT_VERSION.takeIf { request != null }, commentary,
                input.reviewed, input.instrumentUids,
                if (role == DigestRole.OFFICIAL) input.recommendations else emptyList(),
                if (role == DigestRole.OFFICIAL) input.tradeCloses else emptyList(),
                if (role == DigestRole.OFFICIAL) input.tradeTriggers else emptyList(),
                if (role == DigestRole.OFFICIAL) input.tradeReviews else emptyList(),
                input.researchReplay(role, research != null),
                reminders = if (role == DigestRole.OFFICIAL) input.reminders else emptyList())
        } catch (_: Exception) {
            try {
                date.failBeforeRender(run.id, clock.instant())
            } catch (_: Exception) {
                throw IllegalStateException("Digest state transition failed", null)
            }
            logger.warn("Digest run {} failed before rendering", run.id)
            return RunReply.InternalFailure
        }
        date.rendered(run.id, archive, parts)
        return deliverReply(date, date.runs().first { it.id == run.id })
    }

    private fun deliveryReply(date: LockedDigestDate, run: DigestRun): RunReply = when (run.status) {
        DigestRunStatus.DELIVERY_UNKNOWN -> RunReply.DeliveryUnknown(run.date)
        DigestRunStatus.DELIVERY_FAILED -> RunReply.DeliveryFailed(run.date, run.failure ?: DeliveryFailure.REJECTED)
        DigestRunStatus.SENT -> RunReply.Skipped
        DigestRunStatus.RUNNING -> RunReply.Skipped
        DigestRunStatus.RENDERED -> deliverReply(date, run)
        DigestRunStatus.FAILED -> RunReply.Skipped
    }

    private fun deliverReply(date: LockedDigestDate, run: DigestRun): RunReply = when (val delivery = deliver(date, run)) {
        DeliveryState.DELIVERED -> RunReply.Delivered
        DeliveryState.WAITING -> RunReply.Waiting
        DeliveryState.UNKNOWN -> RunReply.DeliveryUnknown(run.date)
        is DeliveryState.FAILED -> RunReply.DeliveryFailed(run.date, delivery.reason)
        DeliveryState.NOOP -> when (run.status) {
            DigestRunStatus.DELIVERY_UNKNOWN -> RunReply.DeliveryUnknown(run.date)
            DigestRunStatus.DELIVERY_FAILED -> RunReply.DeliveryFailed(run.date, run.failure ?: DeliveryFailure.REJECTED)
            else -> RunReply.Skipped
        }
    }

    private fun deliver(date: LockedDigestDate, initialRun: DigestRun): DeliveryState {
        while (true) {
            val run = date.runs().firstOrNull { it.id == initialRun.id } ?: return DeliveryState.NOOP
            if (run.status == DigestRunStatus.SENT) return DeliveryState.DELIVERED
            if (run.status != DigestRunStatus.RENDERED) return DeliveryState.NOOP
            val parts = date.parts(run.id).sortedBy { it.ordinal }
            if (parts.any { it.status == PartStatus.IN_FLIGHT }) {
                val ambiguous = parts.first { it.status == PartStatus.IN_FLIGHT }
                date.unknownPart(run.id, ambiguous.ordinal, clock.instant())
                logger.warn("Digest run {} delivery outcome is unknown", run.id)
                return DeliveryState.UNKNOWN
            }
            val pending = parts.firstOrNull { it.status == PartStatus.PENDING } ?: return DeliveryState.NOOP
            if (run.destination != sender.destination) {
                date.failDelivery(run.id, pending.ordinal, DeliveryFailure.DESTINATION_CHANGED, clock.instant())
                logger.warn("Digest run {} destination changed", run.id)
                return DeliveryState.FAILED(DeliveryFailure.DESTINATION_CHANGED)
            }
            val firstAttempt = run.firstAttemptAt
            val attemptAt = clock.instant()
            val stillInWindow = if (firstAttempt == null) {
                DigestTiming.beforeUnattemptedCutoff(attemptAt, run.date, run.role == DigestRole.OFFICIAL)
            } else attemptAt < DigestTiming.retryDeadline(firstAttempt)
            if (!stillInWindow) {
                date.failDelivery(run.id, pending.ordinal, DeliveryFailure.EXPIRED, attemptAt)
                logger.warn("Digest run {} delivery window expired", run.id)
                return DeliveryState.FAILED(DeliveryFailure.EXPIRED)
            }
            if (pending.notBefore?.isAfter(attemptAt) == true) return DeliveryState.WAITING

            date.beginPart(run.id, pending.ordinal, attemptAt)
            val outcome = try {
                sender.send(pending.html, finalPart = pending.ordinal == parts.last().ordinal)
            } catch (_: Exception) {
                SendOutcome.Unknown
            }
            val currentTime = clock.instant()
            when (outcome) {
                is SendOutcome.Accepted -> date.confirmPart(run.id, pending.ordinal, outcome.messageId, currentTime)
                is SendOutcome.RetryAfter -> {
                    val first = firstAttempt ?: attemptAt
                    val retry = currentTime.plusSeconds(outcome.seconds.coerceIn(1, 3600))
                    if (!retry.isBefore(DigestTiming.retryDeadline(first))) {
                        date.failDelivery(run.id, pending.ordinal, DeliveryFailure.EXPIRED, currentTime)
                        logger.warn("Digest run {} delivery retry expired", run.id)
                        return DeliveryState.FAILED(DeliveryFailure.EXPIRED)
                    }
                    date.deferPart(run.id, pending.ordinal, retry)
                    return DeliveryState.WAITING
                }
                SendOutcome.Rejected -> {
                    date.failDelivery(run.id, pending.ordinal, DeliveryFailure.REJECTED, currentTime)
                    logger.warn("Digest run {} delivery rejected", run.id)
                    return DeliveryState.FAILED(DeliveryFailure.REJECTED)
                }
                SendOutcome.Unknown -> {
                    date.unknownPart(run.id, pending.ordinal, currentTime)
                    logger.warn("Digest run {} delivery outcome is unknown", run.id)
                    return DeliveryState.UNKNOWN
                }
            }
        }
    }

    private fun reconcileBeforeAdmission(date: LockedDigestDate, now: Instant) {
        date.runs().filter { it.status == DigestRunStatus.RUNNING && DigestTiming.runningExpired(now, it.startedAt) }
            .forEach { date.failBeforeRender(it.id, now) }
        date.runs().filter { it.status == DigestRunStatus.RENDERED }.forEach { run ->
            val parts = date.parts(run.id)
            val inFlight = parts.firstOrNull { it.status == PartStatus.IN_FLIGHT }
            if (inFlight != null) {
                date.unknownPart(run.id, inFlight.ordinal, now)
                logger.warn("Digest run {} delivery outcome is unknown", run.id)
                return@forEach
            }
            if (parts.none { it.status == PartStatus.SENT } && run.firstAttemptAt == null &&
                !DigestTiming.beforeUnattemptedCutoff(now, run.date, run.role == DigestRole.OFFICIAL)
            ) {
                parts.firstOrNull { it.status == PartStatus.PENDING }?.let { part ->
                    date.failDelivery(run.id, part.ordinal, DeliveryFailure.EXPIRED, now)
                    logger.warn("Digest run {} delivery window expired", run.id)
                }
                return@forEach
            }
            if (run.firstAttemptAt?.let { now >= DigestTiming.retryDeadline(it) } == true) {
                parts.firstOrNull { it.status == PartStatus.PENDING }?.let { part ->
                    date.failDelivery(run.id, part.ordinal, DeliveryFailure.EXPIRED, now)
                    logger.warn("Digest run {} delivery window expired", run.id)
                }
            }
        }
    }

    private fun officialEligibleFor(now: Instant): Boolean {
        if (!DigestTiming.inOfficialWindow(now) || !DigestTiming.isWeekday(now.moscowDate())) return false
        return DigestTiming.officialEligible(now, calendar.session(now.moscowDate()))
    }

    private fun withDate(date: LocalDate, block: (LockedDigestDate) -> RunReply): RunReply =
        store.tryWithDate(date, block) ?: RunReply.Busy

    private fun replayInput(base: DigestInput, replay: ResearchReplay): DigestInput? {
        if (replay.inputFingerprint != inputFingerprint(base) || replay.capturedAt > base.sheet.capturedAt) return null
        val facts = base.sheet.facts.associateBy { it.id }
        val verified = replay.verifiedFactIds.mapNotNull(facts::get).toSet()
        val withheld = replay.withheldFactIds.mapNotNull(facts::get).toSet()
        if (verified.size != replay.verifiedFactIds.size || withheld.size != replay.withheldFactIds.size) return null
        return base.copy(
            sheet = base.sheet.copy(capturedAt = replay.capturedAt),
            research = DigestResearch(replay.lines, verified, withheld),
            reusedResearchAt = replay.capturedAt,
        )
    }

    private fun DigestInput.researchReplay(role: DigestRole, enabled: Boolean): ResearchReplay? {
        if (!enabled || role != DigestRole.PREVIEW) return null
        return ResearchReplay(
            reusedResearchAt ?: sheet.capturedAt,
            inputFingerprint(this),
            research.lines,
            research.verified.map { it.id }.toSet(),
            research.withheld.map { it.id }.toSet(),
        )
    }

    private fun inputFingerprint(input: DigestInput): String {
        val canonical = buildString {
            append(input.sheet.copy(capturedAt = Instant.EPOCH))
            append('|').append(input.policy)
            append('|').append(input.instrumentUids.toSortedMap())
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8)))
    }

    private fun manualReceipt(destination: String, requestKey: String): String {
        val bytes = "$destination\u0000$requestKey".toByteArray(StandardCharsets.UTF_8)
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }

    private fun DigestRunStatus.reservesOfficialSlot(): Boolean = this != DigestRunStatus.FAILED
    private fun DigestRunStatus.isPendingOrAmbiguous(): Boolean = this == DigestRunStatus.RENDERED ||
        this == DigestRunStatus.DELIVERY_UNKNOWN || this == DigestRunStatus.DELIVERY_FAILED

    private sealed interface DeliveryState {
        data object DELIVERED : DeliveryState
        data object WAITING : DeliveryState
        data object UNKNOWN : DeliveryState
        data object NOOP : DeliveryState
        data class FAILED(val reason: DeliveryFailure) : DeliveryState
    }

    private companion object {
        val logger = LoggerFactory.getLogger(DigestRunner::class.java)
    }
}

private val SCREEN_ALIAS = Regex("S[1-9][0-9]{0,8}")
private val SCREEN_CODE = Regex("[A-Z0-9_./-]{1,32}")
