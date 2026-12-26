package ru.enzolu.invest.digest.decision

import java.math.BigDecimal
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.heldBondCurve
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.time.moscowDate

private data class Candidate(
    val draft: RecommendationDraft, val proposal: TradeProposal, val local: TradeContext,
    val index: Fact, val ordinal: Int, val reference: BigDecimal, val idea: TradeIdea,
    val bondQuote: BondQuoteBasis?,
)

/** Load only the exact board and issue window, including positions since sold out. */
internal fun DigestInput.loadSessions(bars: ru.enzolu.invest.domain.port.MarketBarRepository?): DigestInput {
    if (bars == null) return this
    val through = MarketCalendar.expectedCloseDate(sheet.capturedAt)
    val sessions = previousRecommendations.mapNotNull { item ->
        if (item.draft.trade?.levels == null) return@mapNotNull null
        val from = item.deliveredAt?.moscowDate()?.plusDays(1) ?: return@mapNotNull null
        val end = minOf(through, item.draft.validUntil)
        if (end < from) return@mapNotNull null
        item.draft.uid to bars.findRange(item.draft.code, "TQBR", from, end).mapNotNull { bar ->
            bar.main?.let { MainSessionRange(item.draft.uid, MarketCalendar.confirmationTime(bar.date),
                CurrencyCode.RUB, it.low, it.high) }
        }
    }.toMap()
    return copy(tradeSessions = sessions)
}

/** Evaluate only scoped proposals. An ineligible row must never reserve cash. */
internal fun DigestInput.assessTrades(request: DecisionRequest?, commentary: Commentary): DigestInput {
    val decisions = (commentary as? Commentary.Valid)?.value
    val ideas = decisions?.trades.orEmpty()
    // Official observations may veto conflicting trades but cannot create or size a recommendation.
    val opinions = if (request != null && (request.portfolioReview || ideas.isNotEmpty())) {
        adaptReviewDecisions(request, decisions?.review.orEmpty())
    } else emptyList()
    val reviewDrafts = if (request?.portfolioReview == true) opinions else emptyList()
    val proposed = buildSet {
        ideas.forEach { add(it.instrumentRef to it.accountRef) }
        decisions?.review.orEmpty().forEach { decision ->
            add(decision.instrumentRef to decision.accountRef)
            decision.replacementInstrumentRef?.let { add(it to decision.accountRef) }
        }
    }
    val ambiguousFacts = ambiguousCandidateFacts(request, proposed)
    val conflicts = conflictingProposals(ideas, opinions) + ambiguousFacts
    val previous = previousRecommendations.associateBy { it.draft.uid }
    val notices = mutableListOf<String>()
    val reviews = mutableListOf<TradeReview>()
    val reconciled = mutableSetOf<ru.enzolu.invest.domain.instrument.InstrumentUid>()
    val closes = mutableListOf<TradeClose>()
    val triggers = mutableListOf<TradeTrigger>()
    val rows = mutableListOf<RecommendationDraft>()
    val active = previous.values.filter { it.draft.trade != null }
    for (recommendation in active) {
        val terms = requireNotNull(recommendation.draft.trade)
        val issued = recommendation.deliveredAt ?: continue
        val analysis = analyses.values.singleOrNull { it.sync.snapshot.accountId == terms.accountId } ?: continue
        val snapshot = analysis.sync.snapshot
        if (!snapshot.operationsSynced || snapshot.takenAt < issued) continue
        if (issued.moscowDate() > recommendation.draft.validUntil) {
            closes += TradeClose(recommendation.createdRunId, recommendation.draft.uid, issued, null, null)
            notices += "${recommendation.draft.code} · срок истёк до завершения доставки"
            continue
        }
        val levels = terms.levels
        val entry = terms.onEvent?.let { Entry.Event(it.name) }
            ?: levels?.min?.let { Entry.Range(it, requireNotNull(levels.max)) } ?: Entry.Now
        val uid = recommendation.draft.uid
        val code = recommendation.draft.code
        if ((terms.onEvent != null || terms.invalidateOn != null) && uid !in dividendCoverage) {
            notices += "$code · нет свежей сверки дивидендов для проверки условий"
            continue
        }
        val end = minOf(MarketCalendar.expectedCloseDate(snapshot.takenAt), recommendation.draft.validUntil)
        val sessions = tradeSessions[uid].orEmpty().filter {
            it.uid == uid && it.currency == CurrencyCode.RUB && it.endedAt.moscowDate() > issued.moscowDate() &&
                it.endedAt.moscowDate() <= end && MarketCalendar.isTradingDay(it.endedAt.moscowDate())
        }
        if (levels != null && sessions.map { it.endedAt.moscowDate() }.distinct().size !=
            MarketCalendar.tradingDaysBetween(issued.moscowDate(), end)) {
            notices += "$code · нет данных основной сессии для проверки условий"
            continue
        }
        val signal = TrackedTrade(terms.accountId, recommendation.draft.uid, TradeSide.valueOf(recommendation.draft.action.name),
            issued, recommendation.draft.validUntil, CurrencyCode.RUB, terms.lots.toBigDecimal() * terms.lotSize.toBigDecimal(),
            entry, levels?.below, levels?.above, setOfNotNull(terms.invalidateOn?.name))
        if (!terms.bond && analysis.tradeActions?.splits(recommendation.draft.uid)
                ?.crosses(issued, snapshot.takenAt) != false) {
            notices += "${recommendation.draft.code} · нужна проверка дроблений перед сверкой операций"
            continue
        }
        val result = signal.track(snapshot.takenAt, sessions, analysis.tradeOperations, tradeEvents[uid].orEmpty())
        if (recommendation.triggeredAt != null && result.triggeredAt != recommendation.triggeredAt) {
            notices += "$code · данные сессии изменились, нужна проверка условий"
            continue
        }
        if (result.closedAt == null && snapshot.takenAt.moscowDate() == sheet.date && snapshot.takenAt <= sheet.capturedAt)
            reconciled += uid
        val triggered = result.triggeredAt?.takeIf { entry != Entry.Now && recommendation.triggeredAt == null }
        if (triggered != null) triggers += TradeTrigger(recommendation.createdRunId, uid, triggered)
        result.closedAt?.let { at ->
            // Bond trades may be reported in points. Do not equate them to dirty RUB prices.
            closes += TradeClose(recommendation.createdRunId, recommendation.draft.uid, at, result.executedQuantity,
                result.averagePrice?.amount?.takeUnless { terms.bond }, when (result.status) {
                    SignalStatus.EXECUTED -> CloseReason.EXECUTED
                    SignalStatus.CANCELLED -> CloseReason.INVALIDATED
                    SignalStatus.EXPIRED -> CloseReason.EXPIRED
                    else -> error("Non-terminal trade")
                })
        }
        when {
            result.status == SignalStatus.EXECUTED -> notices +=
                "$code · найдена операция по рекомендации, шт. ${result.executedQuantity?.stripTrailingZeros()?.toPlainString()}"
            result.status == SignalStatus.CANCELLED -> {
                val event = terms.invalidateOn?.takeIf { condition ->
                    tradeEvents[uid].orEmpty().any { it.key == condition.name && it.at == result.closedAt }
                }
                notices += if (event == null) "$code · рекомендация отменена по уровню цены"
                    else "$code · рекомендация отменена. Брокер подтвердил ${event.label()}"
            }
            triggered != null && result.status == SignalStatus.TRIGGERED && terms.onEvent != null ->
                notices += "$code · брокер подтвердил ${requireNotNull(terms.onEvent).label()}, исполнение не подтверждено"
            triggered != null && result.status == SignalStatus.TRIGGERED ->
                notices += "$code · основная сессия затронула диапазон входа, исполнение не подтверждено"
            result.nearTrigger -> notices += "$code · цена в пределах 2 % от контрольного уровня"
            result.status == SignalStatus.EXPIRED -> notices += "$code · срок рекомендации истёк"
            recommendation.reviewBy <= sheet.date -> notices += "$code · пора пересмотреть обоснование"
            recommendation.draft.validUntil <= sheet.date.plusDays(1) -> notices += "$code · скоро истекает срок рекомендации"
        }
    }

    val counts = ideas.mapNotNull { instrumentUids[it.instrumentRef] ?: candidateBuyContexts[it.instrumentRef]?.binding?.uid }
        .groupingBy { it }.eachCount()
    if (request != null && policy != null) for ((ref, group) in ideas.withIndex().groupBy { it.value.accountRef }) {
        val account = analyses[ref]
        val state = account?.policy?.state
        val candidates = mutableListOf<Candidate>()
        for ((order, idea) in group) {
            val candidateContext = candidateBuyContexts[idea.instrumentRef]
            val uid = instrumentUids[idea.instrumentRef] ?: candidateContext?.binding?.uid
            val code = request.instrumentCodes[idea.instrumentRef] ?: candidateContext?.binding?.code
            if (uid == null || code.isNullOrBlank()) {
                notices += "Решение отложено. Не удалось подтвердить инструмент."
                continue
            }
            if (uid in conflicts) continue
            val candidateValuation = if (candidateContext != null) {
                if (idea.side != TradeSide.BUY) continue
                when (val admission = CandidateBuyAdmission.admit(request, candidateContext.binding,
                    candidateContext.evidence, idea, candidateContext.instrument.type, sheet.date)) {
                    is CandidateBuyAdmission.Result.Rejected -> {
                        rows += blockedCandidateDraft(uid, code, idea, admission.reason)
                        continue
                    }
                    is CandidateBuyAdmission.Result.Accepted -> admission.valuationIds
                }
            } else emptySet()
            val action = Advice.valueOf(idea.side.name)
            val buy = idea.side == TradeSide.BUY
            val valid = DecisionValidator.validTradeText(request, idea) && idea.horizonDays in 1..36500 &&
                idea.validUntil.year in 1..9999 && idea.reason.text != idea.counterArgument.text
            val draft = if (valid) RecommendationDraft(uid, code, action,
                InvestmentThesis(if (buy) Stance.POSITIVE else Stance.NEGATIVE, idea.business.text,
                    idea.valuation?.text, idea.horizonDays), idea.validUntil, idea.statements.flatMap { it.evidence }.distinct(),
                idea.reason.text, idea.counterArgument.text, idea.uncertainty.text, setOf("PENDING"))
            else RecommendationDraft(uid, code, action, InvestmentThesis(Stance.NEUTRAL, "Нет подтверждения", null, 1),
                sheet.date, emptyList(), "Нет подтверждения", "Нет подтверждения", "Нет подтверждения", setOf("EVIDENCE"))
            val prior = previous[uid]?.takeIf { it.draft.trade != null }
            val terms = prior?.draft?.trade
            val lastBuy = executedBuys.singleOrNull { it.uid == uid && it.accountId == account?.sync?.snapshot?.accountId }
            fun newer(at: java.time.Instant?) = at != null && request.facts.any { fact ->
                fact.id in idea.reason.evidence && fact.instrumentRef == idea.instrumentRef &&
                    (fact.accountRef == ref || fact.accountRef == null) && fact.date == sheet.date && fact.date > at.moscowDate() &&
                    fact.metric in setOf(FactMetric.LIMIT_EXCESS, FactMetric.BOND_YIELD, FactMetric.DIVIDEND_YIELD, FactMetric.CLOSE_TO,
                        FactMetric.CLOSE_CHANGE, FactMetric.PRICE_CONTRIBUTION)
            }
            val block = when {
                counts[uid] != 1 -> "DUPLICATE"
                !valid -> "EVIDENCE"
                idea.review != null && (prior == null || uid !in reconciled || prior.draft.action != action ||
                    terms?.accountId != account?.sync?.snapshot?.accountId || !newer(prior.deliveredAt)) -> "REVIEW"
                idea.review == null && terms != null -> "ACTIVE"
                buy && idea.review != ReviewKind.CANCELLED && lastBuy != null &&
                    (!newer(lastBuy.at) || lastBuy.reason.normalized() == idea.reason.text.normalized()) -> "REPEAT"
                !buy && idea.review != ReviewKind.CANCELLED &&
                    !hasSellEvidence(request, ref, idea.instrumentRef, idea.reason.evidence) -> "EVIDENCE"
                (idea.onEvent != null || idea.invalidateOn != null) && (uid !in dividendCoverage ||
                    idea.validUntil <= sheet.date || idea.onEvent != null &&
                    (idea.levels?.min != null || idea.onEvent == idea.invalidateOn)) -> "EVENT"
                account == null || state == null || !account.sync.snapshot.operationsSynced ||
                    (accountRefsById.isNotEmpty() &&
                        accountRefsById.entries.singleOrNull { it.value == ref }?.key != account.sync.snapshot.accountId) ||
                    state.totalRub.signum() <= 0 || state.holdings.any { it.pieces.signum() <= 0 || it.valueRub.signum() < 0 } ||
                    sheet.accounts.none { it.ref == ref && it.issues.isEmpty() && it.snapshotDate == sheet.date } -> "ACCOUNT"
                else -> null
            }
            if (block != null) {
                rows += draft.copy(blocks = setOf(block))
                continue
            }
            if (idea.review == ReviewKind.CANCELLED) {
                reviews += TradeReview(requireNotNull(prior).createdRunId, uid, ReviewKind.CANCELLED,
                    idea.reason.text, idea.reason.evidence)
                continue
            }
            val candidate = if (candidateContext != null) {
                resolveCandidate(requireNotNull(account), request, idea, draft, order, candidateContext, candidateValuation)
            } else resolve(requireNotNull(account), request, idea, draft, order)
            if (candidate == null) rows += draft.copy(blocks = setOf("PRICE"))
            else candidates += candidate
        }
        if (candidates.isEmpty()) continue
        val snapshot = requireNotNull(account).sync.snapshot
        val portfolio = requireNotNull(state)
        var checked = validateAccount(candidates, portfolio)
        // Each pass removes at least one invalid review. No rejected sale may contribute proceeds.
        while (true) {
            val rejected = candidates.zip(checked.decisions).mapNotNull { (item, check) ->
                val outcome = check.outcome ?: return@mapNotNull null
                item.takeIf { item.idea.review != null && check.blocks.isEmpty() &&
                    item.mismatches(previous.getValue(item.draft.uid), outcome) }
            }
            if (rejected.isEmpty()) break
            rows += rejected.map { it.draft.copy(blocks = setOf("REVIEW")) }
            candidates.removeAll(rejected.toSet())
            if (candidates.isEmpty()) break
            checked = validateAccount(candidates, portfolio)
        }
        for ((item, check) in candidates.zip(checked.decisions)) {
            val outcome = check.outcome
            if (check.blocks.isNotEmpty() || outcome == null) {
                rows += item.draft.copy(blocks = check.blocks.mapTo(linkedSetOf()) { it.name }.ifEmpty { setOf("POLICY") })
                continue
            }
            val trade = outcome.trade
            val terms = TradeTerms(item.ordinal, snapshot.accountId, ref, item.proposal.trade.lots, outcome.lots, trade.lotSize,
                item.proposal.maxBudgetRub, outcome.amountRub, checked.plan.after.cashRub, item.reference,
                snapshot.takenAt, requireNotNull(item.index.dimension), (item.index.value as FactValue.Decimal).amount,
                item.proposal.confidence, policy.status == PolicyStatus.DRAFT, trade.instrumentType == InstrumentType.BOND,
                item.idea.levels, item.idea.onEvent, item.idea.invalidateOn, item.bondQuote)
            val review = item.idea.review
            if (review != null) {
                val prior = previous.getValue(item.draft.uid)
                reviews += TradeReview(prior.createdRunId, item.draft.uid, review,
                    item.idea.reason.text, item.idea.reason.evidence)
                if (review == ReviewKind.UNCHANGED) continue
            }
            rows += item.draft.copy(blocks = emptySet(), trade = terms, evidence = (item.draft.evidence + item.index.id).distinct())
        }
    }
    val reminders = bondWatch()
    val reserved = conflicts + active.map { it.draft.uid }
    val resolution = resolveRecommendations(
        rows + reviewDrafts.map { it.draft }.filterNot { it.uid in conflicts },
        reminders.filterNot { it.uid in reserved },
    )
    val warnings = (conflicts + resolution.conflicts).map { uid ->
        val ref = instrumentUids.entries.singleOrNull { it.value == uid }?.key
            ?: candidateBuyContexts.entries.singleOrNull { it.value.binding.uid == uid }?.key
        val code = ref?.let { request?.instrumentCodes?.get(it) } ?: "Бумага"
        if (uid in ambiguousFacts) "$code · не удалось однозначно связать данные с бумагой. Решение отложено."
        else "$code · предложения противоречат друг другу по действию, счёту или условиям. Решение отложено."
    }
    return copy(recommendations = resolution.historyRows, reminders = reminders, recommendationConflicts = warnings,
        tradeNotices = notices + warnings, tradeCloses = closes, tradeTriggers = triggers, tradeReviews = reviews)
        .withIssuedCandidateFacts(request, proposed)
}

/** Reject an ambiguous citation before sizing. Renumbering it would change the archived model response. */
private fun DigestInput.ambiguousCandidateFacts(
    request: DecisionRequest?, proposed: Set<Pair<String, String>>,
): Set<InstrumentUid> {
    if (request == null || candidateBuyContexts.isEmpty() || proposed.isEmpty()) return emptySet()
    val baseIds = sheet.facts.mapTo(mutableSetOf()) { it.id }
    val counts = request.facts.groupingBy { it.id }.eachCount()
    val byRef = request.facts.groupBy { it.instrumentRef }
    return proposed.mapNotNullTo(mutableSetOf()) { (ref, account) ->
        val row = candidateBuyContexts[ref] ?: return@mapNotNullTo null
        row.binding.uid.takeIf {
            row.binding.accountRef != account || sheet.instruments.any { it.ref == ref } ||
                instrumentUids.any { (key, value) -> key != ref && value == row.binding.uid } ||
                byRef[ref].orEmpty().any { fact -> fact.id in baseIds || counts[fact.id] != 1 }
        }
    }
}

/** Enrich the immutable publication only after validation. The input portfolio stays unchanged. */
private fun DigestInput.withIssuedCandidateFacts(
    request: DecisionRequest?, proposed: Set<Pair<String, String>>,
): DigestInput {
    if (request == null || candidateBuyContexts.isEmpty()) return this
    val scoped = candidateBuyContexts.filter { (ref, context) ->
        val binding = context.binding
        (ref to binding.accountRef) in proposed && ref == binding.instrumentRef && request.instrumentCodes[ref] == binding.code &&
            binding.uid == context.instrument.uid && binding.code == context.instrument.ticker &&
            sheet.accounts.any { it.ref == binding.accountRef } && ref !in instrumentUids &&
            recommendations.any { draft ->
                val terms = draft.trade
                draft.uid == binding.uid && draft.code == binding.code &&
                    (terms == null || terms.accountId == binding.accountId && terms.accountRef == binding.accountRef)
            }
    }
    if (scoped.isEmpty()) return this
    val extra = request.facts.filter { fact ->
        val row = scoped[fact.instrumentRef] ?: return@filter false
        fact.accountRef == row.binding.accountRef && fact in row.facts && fact !in research.withheld
    }
    val instruments = scoped.map { (ref, row) -> DigestInstrument(ref, row.binding.code, row.binding.code) }
    return copy(
        sheet = sheet.copy(instruments = sheet.instruments + instruments, facts = sheet.facts + extra),
        instrumentUids = instrumentUids + scoped.mapValues { it.value.binding.uid },
    )
}

private fun blockedCandidateDraft(uid: ru.enzolu.invest.domain.instrument.InstrumentUid, code: String,
    idea: TradeIdea, reason: String): RecommendationDraft = RecommendationDraft(uid, code, Advice.BUY,
    InvestmentThesis(Stance.NEUTRAL, "Нет подтверждения", null, 1), idea.validUntil, emptyList(),
    "Нет подтверждения", "Нет подтверждения", "Нет подтверждения", setOf("CANDIDATE_$reason"))

private fun DigestInput.validateAccount(candidates: List<Candidate>, portfolio: PortfolioState): CheckedPlan {
    val contexts = candidates.associate { it.draft.uid to it.local }
    // Conditional proceeds cannot fund another decision or free concentration limits in advance.
    val independent = candidates.filterNot { (it.idea.levels?.min != null || it.idea.onEvent != null) &&
        it.proposal.trade.side == TradeSide.SELL }
    val caps = if (independent.size == candidates.size || independent.none { it.proposal.trade.side == TradeSide.BUY })
        emptyMap() else TradePlan.validate(sheet.date, requireNotNull(policy), portfolio, contexts, independent.map { it.proposal })
        .decisions.filter { it.proposal.trade.side == TradeSide.BUY && it.outcome != null }
        .associate { it.proposal.trade.uid to requireNotNull(it.outcome).lots }
    return TradePlan.validate(sheet.date, requireNotNull(policy), portfolio, contexts, candidates.map { item ->
        val proposal = item.proposal
        caps[item.draft.uid]?.let { proposal.copy(trade = proposal.trade.copy(lots = it)) } ?: proposal
    })
}

private fun Candidate.mismatches(prior: Recommendation, outcome: TradeOutcome): Boolean {
    val old = requireNotNull(prior.draft.trade)
    val same = old.lots == outcome.lots && old.requestedLots == idea.lots &&
        old.lotSize == outcome.trade.lotSize && old.maxBudgetRub.compareTo(idea.maxBudgetRub) == 0 &&
        old.confidence == idea.confidence && old.levels.equivalent(idea.levels) &&
        old.onEvent == idea.onEvent && old.invalidateOn == idea.invalidateOn &&
        prior.draft.validUntil == draft.validUntil && prior.draft.thesis.equivalent(draft.thesis)
    return same != (idea.review == ReviewKind.UNCHANGED)
}

private fun String.normalized() = replace(Regex("""\[F[0-9]+]"""), "").lowercase()
    .replace(Regex("""[^\p{L}]+"""), " ").trim()

private fun InvestmentThesis.equivalent(other: InvestmentThesis) =
    stance == other.stance && horizonDays == other.horizonDays &&
        businessView.normalized() == other.businessView.normalized() &&
        valuationView?.normalized() == other.valuationView?.normalized()

private fun PriceLevels?.equivalent(other: PriceLevels?): Boolean {
    fun PriceLevels?.values() = this?.let { listOf(min, max, below, above).map { it?.stripTrailingZeros() } }
    return values() == other.values()
}

/** Null citations are for review coverage. An actual trade always supplies its own evidence IDs. */
internal fun DigestInput.hasSellEvidence(
    request: DecisionRequest, accountRef: String, instrumentRef: String, cited: Collection<String>? = null,
): Boolean = request.facts.any { fact ->
    fact.metric == FactMetric.LIMIT_EXCESS && fact.date == sheet.date &&
        fact.accountRef == accountRef && fact.instrumentRef == instrumentRef &&
        (cited == null || fact.id in cited) && fact.positiveDecimal(FactSource.CALC, FactUnit.PERCENT_POINTS) &&
        request.facts.count { it.id == fact.id } == 1 && fact in sheet.facts
}

/** A holding has no screened fund quote. Never use a stock multiple to value a fund or a bond. */
internal fun DigestInput.heldValuation(
    request: DecisionRequest, accountRef: String, instrumentRef: String, type: InstrumentType,
    cited: Collection<String>? = null,
): Set<String> {
    val scoped = request.facts.filter { it.accountRef == accountRef && it.instrumentRef == instrumentRef &&
        (cited == null || it.id in cited) && it in sheet.facts }
    return when (type) {
        InstrumentType.SHARE -> scoped.filter { it.shareValuation(sheet.date) }.map { it.id }.toSet()
        InstrumentType.BOND -> {
            val issue = scoped.singleOrNull { it.metric == FactMetric.BOND_YIELD } ?: return emptySet()
            val curve = heldBondCurve(issue, request.facts) ?: return emptySet()
            if ((cited == null || curve.id in cited) && curve in sheet.facts && request.bondCurveRefs[issue.id] == curve.id)
                setOf(issue.id, curve.id) else emptySet()
        }
        InstrumentType.ETF, InstrumentType.CURRENCY -> emptySet()
    }
}

private fun DigestInput.resolve(
    account: AccountAnalysis, request: DecisionRequest, idea: TradeIdea, draft: RecommendationDraft, order: Int,
): Candidate? {
    val uid = draft.uid
    val position = account.positions.singleOrNull { it.position.instrumentUid == uid } ?: return null
    val instrument = position.instrument?.takeIf { it.uid == uid && it.currency == CurrencyCode.RUB &&
        it.type != InstrumentType.CURRENCY && it.lot > 0 } ?: return null
    val profile = account.profiles[uid] ?: return null
    if (position.freshness != ru.enzolu.invest.digest.analysis.Freshness.FRESH) return null
    val snapshot = account.sync.snapshot
    if (snapshot.takenAt.moscowDate() != sheet.date || snapshot.takenAt > sheet.capturedAt) return null
    val held = position.position
    val clean = held.currentPrice?.takeIf { it.currency == CurrencyCode.RUB && it.amount.signum() > 0 } ?: return null
    if (held.quantity.signum() <= 0 || clean * held.quantity != held.marketValue) return null
    val bond = instrument.type == InstrumentType.BOND
    val accrued = if (bond) held.accruedInterest?.takeIf { it.currency == CurrencyCode.RUB && it.amount.signum() >= 0 }
        ?.amount?.divide(held.quantity, BigMath.MC) ?: return null else BigDecimal.ZERO
    val index = request.tradeBenchmark(bond, MarketCalendar.expectedCloseDate(sheet.capturedAt)) ?: return null
    val valuation = heldValuation(request, idea.accountRef, idea.instrumentRef, instrument.type, idea.valuation?.evidence.orEmpty())
    val evidence = request.facts.filter {
        (it.date == sheet.date || it.metric in setOf(FactMetric.PE_RATIO, FactMetric.DIVIDEND_YIELD) &&
            it.date in sheet.date.minusDays(7)..sheet.date) &&
            it.metric !in setOf(FactMetric.EFFECTIVE_DATE, FactMetric.RATE_UP_1PP, FactMetric.EVENT_AMOUNT)
    }.associate { it.id to TradeEvidence(it.date, it.id in valuation) }
    val lastBuy = account.tradeOperations.filter { it.accountId == snapshot.accountId && it.instrumentUid == uid &&
        it.state == OperationState.EXECUTED && it.type == OperationType.BUY }.maxOfOrNull { it.ts.moscowDate() }
    val loss = held.averagePrice?.takeIf { it.currency == CurrencyCode.RUB && it.amount.signum() > 0 }
        ?.let { Ratio.of(it - clean, it) }
    // Require the stricter pre-event rule until absence of catalysts can be proven.
    val local = TradeContext(profile, snapshot.tradingDate, lastBuy, true, loss, null, null, evidence)
    val levels = idea.levels
    if (levels != null && (bond || position.series?.board != "TQBR" || position.series.secid != draft.code ||
            levels.below?.let { clean.amount <= it } == true || levels.above?.let { clean.amount >= it } == true ||
            MarketCalendar.nextTradingDay(sheet.date) > idea.validUntil)) return null
    val reference = clean.amount + accrued
    val worst = (if (idea.side == TradeSide.BUY) levels?.max else levels?.min) ?: reference
    val trade = ProposedTrade(uid, idea.side, idea.lots, instrument.lot, worst, order,
        instrumentType = instrument.type)
    val proposal = TradeProposal(trade, idea.maxBudgetRub, idea.confidence, idea.validUntil,
        (idea.business.evidence + idea.reason.evidence + idea.valuation?.evidence.orEmpty()).toSet(),
        (idea.counterArgument.evidence + idea.uncertainty.evidence).toSet(), valuation)
    val proof = if (bond && instrument.ticker == draft.code && position.series?.board == instrument.classCode &&
        position.series.secid == draft.code) {
        val bar = position.recentBars.singleOrNull { it.date == sheet.date }
        instrument.bondQuote(bar, position.bond?.schedule, sheet.capturedAt, reference)?.takeIf {
            it.accruedRub.multiply(held.quantity).compareTo(requireNotNull(held.accruedInterest).amount) == 0
        }
    } else null
    return Candidate(draft, proposal, local, index, 4 + order, reference, idea, proof)
}

private fun DigestInput.resolveCandidate(
    account: AccountAnalysis, request: DecisionRequest, idea: TradeIdea, draft: RecommendationDraft,
    order: Int, candidate: CandidateBuyContext, valuationIds: Set<String>,
): Candidate? {
    val uid = candidate.binding.uid
    val snapshot = account.sync.snapshot
    if (candidate.instrument.uid != uid || candidate.instrument.ticker != draft.code ||
        candidate.instrument.currency != CurrencyCode.RUB || candidate.instrument.type == InstrumentType.CURRENCY ||
        candidate.instrument.lot <= 0 || candidate.priceRub.signum() <= 0 ||
        snapshot.takenAt.moscowDate() != sheet.date || snapshot.takenAt > sheet.capturedAt ||
        account.policy?.state == null) return null
    if (idea.side != TradeSide.BUY || candidate.binding.accountRef != idea.accountRef ||
        candidate.binding.accountId != snapshot.accountId) return null
    val bond = candidate.instrument.type == InstrumentType.BOND
    val index = request.tradeBenchmark(bond, MarketCalendar.expectedCloseDate(sheet.capturedAt)) ?: return null
    if (candidate.benchmark != null && candidate.benchmark != index) return null
    val close = candidate.facts.singleOrNull { it.metric == FactMetric.CLOSE_TO } ?: return null
    if (!candidate.hasCurrentQuote(sheet.capturedAt) || close.date != index.date ||
        request.facts.singleOrNull { it.id == close.id } != close) return null
    val proof = candidate.bondQuote?.takeIf {
        bond && it.board == candidate.instrument.classCode &&
            it.matches(uid, draft.code, sheet.date, candidate.priceRub) &&
            it.nominalRub.compareTo(candidate.instrument.nominal?.amount ?: return null) == 0 &&
            candidate.instrument.nominal?.currency == CurrencyCode.RUB && candidate.instrument.bondTickPoints == it.tickPoints
    }
    val evidence = candidate.tradeEvidence.filter { (id, proof) ->
        val fact = candidate.facts.singleOrNull { it.id == id } ?: return@filter false
        proof.date == fact.date && proof.date <= sheet.date && fact.accountRef == idea.accountRef &&
            fact.instrumentRef == idea.instrumentRef && request.facts.singleOrNull { it.id == id } == fact
    }
    // Outside-portfolio candidates have no average purchase price. Zero loss
    // means averaging-down guard is inapplicable to their first lot.
    val local = TradeContext(candidate.profile, sheet.date, null, true, Ratio.ZERO, 0, null, evidence)
    val worst = idea.levels?.max ?: candidate.priceRub
    val trade = ProposedTrade(uid, TradeSide.BUY, idea.lots, candidate.instrument.lot, worst, order,
        instrumentType = candidate.instrument.type)
    val valuation = valuationIds.takeIf { ids -> ids.all { evidence[it]?.valuation == true } }.orEmpty()
    val proposal = TradeProposal(trade, idea.maxBudgetRub, idea.confidence, idea.validUntil,
        (idea.business.evidence + idea.reason.evidence + idea.valuation?.evidence.orEmpty()).toSet(),
        (idea.counterArgument.evidence + idea.uncertainty.evidence).toSet(), valuation)
    return Candidate(draft, proposal, local, index, 4 + order, candidate.priceRub, idea, proof)
}
