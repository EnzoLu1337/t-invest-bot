package ru.enzolu.invest.digest.facts

import java.time.LocalDate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Collections
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.evaluation.ShadowExecutionEvaluator
import ru.enzolu.invest.analytics.policy.ForbiddenFeatureHeld
import ru.enzolu.invest.analytics.policy.IlliquidHeld
import ru.enzolu.invest.analytics.policy.LimitBreach
import ru.enzolu.invest.analytics.policy.QualifiedOnlyHeld
import ru.enzolu.invest.analytics.policy.RatingBelowMinimum
import ru.enzolu.invest.analytics.policy.RatingUnknownHeld
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.decision.CandidateBuyContext
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.decision.hasCurrentQuote
import ru.enzolu.invest.digest.decision.currentForCandidate
import ru.enzolu.invest.digest.decision.allowsCandidate
import ru.enzolu.invest.digest.decision.positiveDecimal
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.CloseReason
import ru.enzolu.invest.domain.digest.ContextAvailability
import ru.enzolu.invest.domain.digest.ContextMoney
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.PolicyContext
import ru.enzolu.invest.domain.digest.RecommendationContext
import ru.enzolu.invest.domain.digest.RecommendationOutcomeContext
import ru.enzolu.invest.domain.digest.SandboxExecutionContext
import ru.enzolu.invest.domain.digest.SandboxPositionContext
import ru.enzolu.invest.domain.digest.SandboxRecommendationContext
import ru.enzolu.invest.domain.digest.CorporateEventContext
import ru.enzolu.invest.domain.digest.IssuerReportContext
import ru.enzolu.invest.domain.digest.PolicyBlockContext
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.port.CandidatePromotion
import ru.enzolu.invest.domain.port.CandidatePromotionResult
import ru.enzolu.invest.domain.port.MacroEvent

/** Local analyses stay in digest and are not included in a provider or storage projection. */
data class DigestInput(
    val sheet: FactSheet,
    val policy: InvestmentPolicy?,
    val analyses: Map<String, AccountAnalysis>,
    val research: DigestResearch = DigestResearch(),
    internal val reusedResearchAt: java.time.Instant? = null,
    internal val reviewed: Set<InstrumentUid> = emptySet(),
    internal val testPreview: Boolean = false,
    internal val instrumentUids: Map<String, InstrumentUid> = emptyMap(),
    internal val previousRecommendations: List<ru.enzolu.invest.domain.digest.Recommendation> = emptyList(),
    internal val recommendations: List<ru.enzolu.invest.domain.digest.RecommendationDraft> = emptyList(),
    internal val tradeCloses: List<ru.enzolu.invest.domain.digest.TradeClose> = emptyList(),
    internal val tradeTriggers: List<ru.enzolu.invest.domain.digest.TradeTrigger> = emptyList(),
    internal val tradeSessions: Map<InstrumentUid, List<ru.enzolu.invest.analytics.policy.MainSessionRange>> = emptyMap(),
    internal val tradeReviews: List<ru.enzolu.invest.domain.digest.TradeReview> = emptyList(),
    internal val executedBuys: List<ru.enzolu.invest.domain.digest.ExecutedBuy> = emptyList(),
    internal val dividendCoverage: Set<InstrumentUid> = emptySet(),
    internal val tradeEvents: Map<InstrumentUid, List<ru.enzolu.invest.analytics.policy.ConfirmedEvent>> = emptyMap(),
    internal val tradeNotices: List<String> = emptyList(),
    internal val recommendationConflicts: List<String> = emptyList(),
    internal val reminders: List<ru.enzolu.invest.domain.digest.RecommendationDraft> = emptyList(),
    internal val calendarEvents: List<MacroEvent> = emptyList(),
    internal val sandboxContext: SandboxRecommendationContext = SandboxRecommendationContext(),
    /** Candidate contexts are admitted only after exact identity and evidence checks. */
    internal val candidateBuyContexts: Map<String, CandidateBuyContext> = emptyMap(),
    /** Local persisted account identities never leave the run. */
    val accountRefsById: Map<Long, String> = emptyMap(),
    internal val reviewCandidates: List<ReviewCandidate> = emptyList(),
    /** Owner-facing diagnostics only. Never include these in the provider request. */
    internal val weeklyScreenMessage: String? = null,
    /** Exact validated projection for local observation labels. Never part of the archive or research cache. */
    internal val observationRequest: DecisionRequest? = null,
) {
    /** Add local candidate contexts after the portfolio sheet is built. */
    fun withCandidateBuyContexts(contexts: Map<String, CandidateBuyContext>): DigestInput {
        val counts = contexts.values.groupingBy { it.binding.accountId to it.binding.uid }.eachCount()
        return copy(candidateBuyContexts = contexts.filter { (ref, context) ->
            val binding = context.binding
            counts[binding.accountId to binding.uid] == 1 && binding.instrumentRef == ref &&
                accountRefsById[binding.accountId] == binding.accountRef && binding.uid == context.instrument.uid &&
                binding.code == context.instrument.ticker && ref !in instrumentUids && context.facts.all {
                    it.accountRef == binding.accountRef && it.instrumentRef == ref
                }
        })
    }

    fun withReviewCandidates(candidates: List<ReviewCandidate>, screenMessage: String? = null): DigestInput =
        copy(reviewCandidates = candidates, weeklyScreenMessage = screenMessage)
}

/** Adds a sanitized sandbox projection after the local instrument refs are known. */
fun DigestInput.withSandboxContext(
    state: ContextAvailability,
    portfolio: PortfolioSnapshot?,
    orders: List<ShadowOrder>,
    now: Instant,
): DigestInput {
    val refs = instrumentUids.entries.associate { it.value to it.key }
    fun Money.context() = ContextMoney(amount, currency)
    val positions = portfolio?.positions.orEmpty().mapNotNull { position ->
        val ref = refs[position.instrumentUid] ?: return@mapNotNull null
        SandboxPositionContext(
            instrumentRef = ref,
            quantity = position.quantity,
            marketValue = position.marketValue.context(),
            averagePrice = position.averagePrice?.context(),
            costBasisComplete = position.averagePrice != null,
        )
    }.sortedBy { it.instrumentRef }.take(MAX_CONTEXT_POSITIONS)
    val executions = orders.mapNotNull { order ->
        val ref = refs[order.instrumentUid] ?: return@mapNotNull null
        val quality = ShadowExecutionEvaluator.evaluate(order)
        SandboxExecutionContext(
            recommendationRunId = order.recommendationRunId,
            instrumentRef = ref,
            side = order.side,
            requestedLots = order.requestedLots,
            executedLots = order.executedLots,
            status = order.status,
            fillRatio = quality.fillRatio,
            adverseSlippage = quality.adverseSlippage,
            ageDays = ChronoUnit.DAYS.between(order.issuedDate, sheet.date).coerceAtLeast(0),
        )
    }.sortedWith(compareBy<SandboxExecutionContext> { it.ageDays }.thenBy { it.instrumentRef })
        .take(MAX_CONTEXT_EXECUTIONS)
    return copy(sandboxContext = SandboxRecommendationContext(
        state = state,
        ageDays = portfolio?.let { ChronoUnit.DAYS.between(it.takenAt, now).coerceAtLeast(0) },
        total = portfolio?.totalValue?.context(),
        cash = portfolio?.cash?.context(),
        positions = positions,
        executions = executions,
    ))
}

/** Exact observations bind verification to values and dates, even if a different sheet reuses IDs. */
class DigestResearch internal constructor(
    val lines: List<String> = emptyList(),
    internal val verified: Set<Fact> = emptySet(),
    internal val withheld: Set<Fact> = emptySet(),
    internal val fxGaps: List<String> = emptyList(),
    val news: ru.enzolu.invest.domain.review.ReviewNews? = null,
)

/** Bounded structured facts available to the review layer. Raw research lines never leave this module. */
fun DigestInput.reviewFacts(includeCandidates: Boolean): List<Fact> {
    val verified = research.verified.filter { !it.metric.localOnly && it.date <= sheet.date }
    if (!includeCandidates) return verified.distinctBy(Fact::id)
    val candidates = candidateBuyContexts.values.flatMap { it.facts }
        .filter { !it.metric.localOnly && it.date <= sheet.date && it !in research.withheld }
    return (verified + candidates).distinctBy(Fact::id)
}

/** A dated curve can lag until the next publication, but not beyond the previous main session. */
internal fun Fact.isStaleMoexObservation(today: LocalDate, expectedClose: LocalDate): Boolean =
    source == FactSource.MOEX_ISS && when (metric) {
        FactMetric.INDEX_CLOSE -> date < expectedClose
        FactMetric.CURVE_YIELD -> date < MarketCalendar.previousTradingDay(today)
        else -> false
    }

internal const val RECOVERED = "RECOVERED"

/** Use the nearest standard G-curve tenor, never the nearest point left after a data gap. */
internal fun DigestInput.heldBondCurve(issue: Fact, facts: List<Fact>): Fact? {
    if (issue.metric != FactMetric.BOND_YIELD || issue.date != sheet.date ||
        !issue.positiveDecimal(FactSource.MOEX_ISS, FactUnit.PERCENT)) return null
    val uid = instrumentUids[issue.instrumentRef] ?: return null
    val position = analyses[issue.accountRef]?.positions?.singleOrNull { it.position.instrumentUid == uid } ?: return null
    if (position.instrument?.uid != uid || position.instrument.type != InstrumentType.BOND) return null
    val duration = (position.bond?.metrics as? FixedBondMetrics)?.macaulayYears?.takeIf { it.signum() > 0 } ?: return null
    val distances = listOf(1, 3, 5, 10).associateWith { (duration - it.toBigDecimal()).abs() }
    val shortest = distances.values.min()
    val tenor = distances.entries.singleOrNull { it.value == shortest }?.key ?: return null
    return facts.singleOrNull {
        it.metric == FactMetric.CURVE_YIELD && it.date == issue.date && it.dimension == tenor.toString() &&
            it.accountRef == null && it.instrumentRef == null
    }?.takeIf { it.positiveDecimal(FactSource.MOEX_ISS, FactUnit.PERCENT) }
}

/** Model projection contains only current eligible portfolio facts and dated market observations. */
fun DigestInput.modelRequest(includeScreenedCandidates: Boolean = false): DecisionRequest? {
    val sheet = sheet
    if (!sheet.commentaryAllowed) return null
    val allowedAccounts = sheet.accounts.filter { it.type != ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA }
    val currentAccountRefs = allowedAccounts.filter { account ->
        account.snapshotDate == sheet.date && account.issues.isEmpty()
    }.map { it.ref }.toSet()
    val expectedIndexDate = MarketCalendar.expectedCloseDate(sheet.capturedAt)
    fun scoped(fact: Fact): Boolean = fact.accountRef in currentAccountRefs &&
        (fact.instrumentRef == null || sheet.accounts.any { account ->
            account.ref == fact.accountRef && account.holdings.any {
                it.instrumentRef == fact.instrumentRef && fact.id in it.factIds
            }
        })
    val eligible = sheet.facts.filter {
        it !in research.withheld && !it.metric.localOnly && it.dimension != RECOVERED && it.metric != FactMetric.EFFECTIVE_DATE
    }.filter { fact ->
        when (fact.source) {
            FactSource.POLICY -> false
            FactSource.TINVEST -> scoped(fact) && fact.date <= sheet.date
            FactSource.CALC -> scoped(fact) && when (fact.metric) {
                FactMetric.CLOSE_CHANGE -> fact.date == expectedIndexDate
                FactMetric.EVENT_AMOUNT -> fact.date > sheet.date && fact.date <= sheet.date.plusDays(14)
                else -> fact.date == sheet.date
            }
            FactSource.MOEX_ISS -> fact.date <= sheet.date && when (fact.metric) {
                FactMetric.CLOSE_FROM -> scoped(fact) && fact.date == MarketCalendar.previousTradingDay(expectedIndexDate)
                FactMetric.CLOSE_TO -> scoped(fact) && fact.date == expectedIndexDate
                FactMetric.EVENT_DATE -> fact.instrumentRef != null && scoped(fact) &&
                    (fact.value as? FactValue.Day)?.date?.let { it > sheet.date && it <= sheet.date.plusDays(14) } == true
                FactMetric.INDEX_CLOSE -> fact.date == expectedIndexDate
                else -> !fact.isStaleMoexObservation(sheet.date, expectedIndexDate)
            }
            FactSource.CBR -> fact.date <= sheet.date
        }
    }
    val highlights = eligible.highlights()
    val observations = eligible.filter { it.metric !in RANKED || it.id in highlights }
    val effectiveDates = sheet.facts.filter { it.metric == FactMetric.EFFECTIVE_DATE }.filter { effective ->
        observations.any { observation ->
            observation.source == effective.source && observation.date == effective.date &&
                observation.accountRef == effective.accountRef && observation.instrumentRef == effective.instrumentRef &&
                observation.dimension == effective.dimension
        }
    }
    val policy = policy ?: return null
    val contexts = candidateBuyContexts.filterValues {
        it.binding.accountRef in currentAccountRefs &&
            policy.universe.allowsCandidate(it.instrument.type, it.instrument.classCode, it.instrument.qualifiedOnly)
    }
    val candidateFacts = contexts.values.flatMap { it.facts }
        .filter { !it.metric.localOnly && it.date <= sheet.date && it !in research.withheld }
    val currentFacts = observations + effectiveDates + candidateFacts
    val codePattern = Regex("[A-Z0-9_./-]{1,32}")
    val instrumentsWithFacts = currentFacts.mapNotNull(Fact::instrumentRef).toSet()
    val codeMap = sheet.instruments.asSequence()
        .filter { it.ref in instrumentsWithFacts }
        .associate { it.ref to it.code.takeIf(codePattern::matches).orEmpty() }
    val candidateCodes = contexts.filterValues { row -> row.facts.any { it in candidateFacts } }
        .mapValues { it.value.binding.code }
    val tradable = contexts.filterValues { row ->
        policy.status == PolicyStatus.APPROVED &&
            CandidatePromotion.admitBuy(row.binding, row.evidence) is CandidatePromotionResult.BoundBuy &&
            row.facts.all { it in candidateFacts && it.currentForCandidate(sheet.date, expectedIndexDate) } &&
            row.binding.evidenceIds.all { id -> row.facts.any { it.id == id } } &&
            row.hasCurrentQuote(sheet.capturedAt)
    }.keys
    val screenedCodes = if (includeScreenedCandidates) {
        reviewCandidates.associate { it.instrumentRef to it.code }
    } else {
        emptyMap()
    }
    val immutableCodes = Collections.unmodifiableMap(LinkedHashMap(codeMap + candidateCodes + screenedCodes))
    val immutableAllocation = Collections.unmodifiableMap(LinkedHashMap(policy.strategic.allocation))
    val refs = instrumentUids.entries.associate { it.value to it.key }
    val held = instrumentUids.keys.intersect(
        sheet.accounts.flatMap { it.holdings.mapNotNull { holding -> holding.instrumentRef } }.toSet(),
    ).intersect(immutableCodes.keys)
    val heldTypes = analyses.filterKeys { it in currentAccountRefs }.values.flatMap { it.positions }
        .mapNotNull { view -> view.instrument?.takeIf { it.uid == view.position.instrumentUid } }
        .groupBy { it.uid }.mapNotNull { (uid, instruments) ->
            val ref = refs[uid]?.takeIf { it in held } ?: return@mapNotNull null
            val type = instruments.map { it.type }.distinct().singleOrNull() ?: return@mapNotNull null
            if (type == InstrumentType.CURRENCY) null else ref to type
        }.toMap()
    val types = heldTypes + tradable.associateWith { contexts.getValue(it).instrument.type }
    val curveRefs = currentFacts.filter { it.metric == FactMetric.BOND_YIELD && heldTypes[it.instrumentRef] == InstrumentType.BOND }
        .mapNotNull { issue -> heldBondCurve(issue, currentFacts)?.let { issue.id to it.id } }.toMap()
    val closes = tradeCloses.groupBy { it.uid }.mapValues { (_, rows) -> rows.maxBy { it.at } }
    val triggers = tradeTriggers.mapTo(mutableSetOf()) { it.uid }
    val cancelled = tradeReviews.filter { it.kind == ru.enzolu.invest.domain.digest.ReviewKind.CANCELLED }.mapTo(mutableSetOf()) { it.uid }
    val outcomes = previousRecommendations.mapNotNull { recommendation ->
        val ref = refs[recommendation.draft.uid] ?: return@mapNotNull null
        val close = closes[recommendation.draft.uid]
        val status = when {
            close?.reason == CloseReason.EXECUTED -> "EXECUTED"
            close?.reason == CloseReason.INVALIDATED || recommendation.draft.uid in cancelled -> "INVALIDATED"
            close?.reason == CloseReason.EXPIRED -> "EXPIRED"
            recommendation.draft.uid in triggers -> "TRIGGERED"
            recommendation.draft.validUntil < sheet.date -> "EXPIRED"
            else -> "ACTIVE"
        }
        RecommendationOutcomeContext(
            instrumentRef = ref,
            action = recommendation.draft.action,
            status = status,
            version = recommendation.version,
            horizonDays = recommendation.draft.thesis.horizonDays,
            confidence = recommendation.draft.trade?.confidence,
            validUntil = recommendation.draft.validUntil,
            triggered = recommendation.draft.uid in triggers,
            closed = close != null,
            executedQuantity = close?.quantity,
            averagePriceRub = close?.averageRub,
            closeReason = close?.reason,
        )
    }.sortedBy { it.instrumentRef }.take(MAX_CONTEXT_OUTCOMES)
    val policyBlocks = buildList {
        sheet.issues.forEach { add(PolicyBlockContext(null, null, "INPUT_${it.name}")) }
        analyses.forEach { (accountRef, analysis) ->
            analysis.policy?.deviations.orEmpty().forEach { deviation ->
                val uid = when (deviation) {
                    is ForbiddenFeatureHeld -> refs[deviation.uid]
                    is RatingUnknownHeld -> refs[deviation.uid]
                    is RatingBelowMinimum -> refs[deviation.uid]
                    is IlliquidHeld -> refs[deviation.uid]
                    is QualifiedOnlyHeld -> refs[deviation.uid]
                    is LimitBreach -> refs.entries.firstOrNull { it.key.value == deviation.subject }?.value
                    else -> null
                }
                add(PolicyBlockContext(accountRef, uid, deviation::class.simpleName ?: "POLICY"))
            }
        }
    }.distinct()
        .sortedWith(compareBy<PolicyBlockContext> { it.accountRef.orEmpty() }
            .thenBy { it.instrumentRef.orEmpty() }
            .thenBy { it.code })
        .take(MAX_CONTEXT_BLOCKS)
    val corporate = sheet.corporate.orEmpty().mapNotNull { row ->
        val ref = row.subject?.takeIf { it in instrumentUids.keys }
        val values = row.values.filterKeys { it in CORPORATE_VALUE_KEYS }
        if (row.role.isBlank() || (ref == null && row.values.isEmpty())) null
        else CorporateEventContext(row.accountRef, ref, row.role, row.date, values)
    }.take(MAX_CONTEXT_CORPORATE)
    val issuerMetrics = setOf(
        FactMetric.PE_RATIO, FactMetric.DIVIDEND_YIELD, FactMetric.CONSENSUS_TARGET_PRICE,
        FactMetric.CONSENSUS_TARGET_LOW, FactMetric.CONSENSUS_TARGET_HIGH,
        FactMetric.CONSENSUS_BUY_COUNT, FactMetric.CONSENSUS_HOLD_COUNT,
        FactMetric.CONSENSUS_SELL_COUNT, FactMetric.CONSENSUS_RECOMMENDATION,
    )
    val issuerReports = currentFacts.filter { it.instrumentRef != null && it.metric in issuerMetrics }
        .groupBy { it.instrumentRef!! }
        .entries.sortedBy { it.key }
        .take(MAX_CONTEXT_ISSUERS)
        .map { (ref, facts) ->
            IssuerReportContext(ref, facts.sortedWith(compareBy<Fact> { it.metric.name }.thenBy { it.date }.thenBy { it.id })
                .take(MAX_CONTEXT_ISSUER_FACTS))
        }
    val strategic = policy.strategic
    return DecisionRequest(
        facts = Collections.unmodifiableList(ArrayList(currentFacts)),
        instrumentCodes = immutableCodes,
        heldInstrumentRefs = Collections.unmodifiableSet(held),
        candidateInstrumentRefs = Collections.unmodifiableSet(tradable),
        instrumentTypes = Collections.unmodifiableMap(types),
        bondCurveRefs = Collections.unmodifiableMap(curveRefs),
        screenedCandidates = if (includeScreenedCandidates) reviewCandidates else emptyList(),
        rechecked = Collections.unmodifiableSet(observations.filter { it in research.verified }.map { it.id }.toSet()),
        policy = PolicyContext(policy.status, immutableAllocation, policy.strategic.maxDrawdownAlert),
        context = RecommendationContext(
            sandbox = sandboxContext,
            outcomes = outcomes,
            riskProfile = strategic.riskProfile,
            horizonYears = strategic.horizonYears,
            monthlyContributionRub = strategic.contributions.monthlyRub,
            contributionDay = strategic.contributions.dayOfMonth,
            liquidity = ru.enzolu.invest.domain.digest.LiquidityContext(
                policy.limits.liquidity.sharesMinAvgDailyValueRub,
                policy.limits.liquidity.bondsMinAvgDailyValueRub,
            ),
            corporateEvents = corporate,
            issuerReports = issuerReports,
            policyBlocks = policyBlocks,
        ),
    )
}

// v2 covers the three largest absolute moves of each kind per account, not the whole price table.
private val RANKED = setOf(FactMetric.PRICE_CONTRIBUTION, FactMetric.CLOSE_CHANGE)
internal fun List<Fact>.highlights(): Set<String> = filter { it.metric in RANKED }
    .groupBy { it.accountRef to it.metric }.values.flatMap { group ->
        group.sortedByDescending { (it.value as FactValue.Decimal).amount.abs() }.take(3).map { it.id }
    }.toSet()

private const val MAX_CONTEXT_POSITIONS = 50
private const val MAX_CONTEXT_EXECUTIONS = 30
private const val MAX_CONTEXT_OUTCOMES = 30
private const val MAX_CONTEXT_BLOCKS = 50
private const val MAX_CONTEXT_CORPORATE = 40
private const val MAX_CONTEXT_ISSUERS = 30
private const val MAX_CONTEXT_ISSUER_FACTS = 12
private val CORPORATE_VALUE_KEYS = setOf(
    "checkStatus", "lastBuy", "record", "payment", "reportPeriod", "perShare", "currency",
    "quantity", "snapshotAt", "anchorAt", "reconciledAt", "basis", "estimatedAmount", "warningCode",
    "eventKind", "dateField", "sourceAt", "utcDate", "moscowDate", "detectedAt",
)
