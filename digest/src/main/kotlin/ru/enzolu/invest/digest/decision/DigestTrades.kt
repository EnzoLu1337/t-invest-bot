package ru.enzolu.invest.digest.decision

import java.math.BigDecimal
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.time.moscowDate

private data class Candidate(
    val draft: RecommendationDraft, val proposal: TradeProposal, val local: TradeContext,
    val index: Fact, val ordinal: Int, val reference: BigDecimal, val levels: PriceLevels?,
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
    val ideas = (commentary as? Commentary.Valid)?.value?.trades.orEmpty()
    val previous = previousRecommendations.associateBy { it.draft.uid }
    val notices = mutableListOf<String>()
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
        val entry = levels?.min?.let { Entry.Range(it, requireNotNull(levels.max)) } ?: Entry.Now
        val uid = recommendation.draft.uid
        val code = recommendation.draft.code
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
            entry, levels?.below, levels?.above)
        if (!terms.bond && analysis.tradeActions?.splits(recommendation.draft.uid)
                ?.crosses(issued, snapshot.takenAt) != false) {
            notices += "${recommendation.draft.code} · нужна проверка дроблений перед сверкой операций"
            continue
        }
        val result = signal.track(snapshot.takenAt, sessions, analysis.tradeOperations)
        if (recommendation.triggeredAt != null && result.triggeredAt != recommendation.triggeredAt) {
            notices += "$code · данные сессии изменились, нужна проверка условий"
            continue
        }
        val triggered = result.triggeredAt?.takeIf { entry is Entry.Range && recommendation.triggeredAt == null }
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
            result.status == SignalStatus.CANCELLED -> notices += "$code · рекомендация отменена по уровню цены"
            triggered != null && result.status == SignalStatus.TRIGGERED ->
                notices += "$code · основная сессия затронула диапазон входа, исполнение не подтверждено"
            result.nearTrigger -> notices += "$code · цена в пределах 2 % от контрольного уровня"
            result.status == SignalStatus.EXPIRED -> notices += "$code · срок рекомендации истёк"
            recommendation.reviewBy <= sheet.date -> notices += "$code · пора пересмотреть обоснование"
            recommendation.draft.validUntil <= sheet.date.plusDays(1) -> notices += "$code · скоро истекает срок рекомендации"
        }
    }

    val counts = ideas.mapNotNull { instrumentUids[it.instrumentRef] }.groupingBy { it }.eachCount()
    if (request != null && policy != null) for ((ref, group) in ideas.withIndex().groupBy { it.value.accountRef }) {
        val account = analyses[ref]
        val state = account?.policy?.state
        val candidates = mutableListOf<Candidate>()
        for ((order, idea) in group) {
            val uid = instrumentUids[idea.instrumentRef]
            val code = request.instrumentCodes[idea.instrumentRef]
            if (uid == null || code.isNullOrBlank()) {
                notices += "Решение отложено. Не удалось подтвердить инструмент."
                continue
            }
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
            val block = when {
                counts[uid] != 1 -> "DUPLICATE"
                !valid -> "EVIDENCE"
                !buy && request.facts.none { it.id in idea.reason.evidence && it.metric == FactMetric.LIMIT_EXCESS &&
                    it.instrumentRef == idea.instrumentRef && it.accountRef == ref } -> "EVIDENCE"
                previous[uid]?.draft?.trade != null -> "ACTIVE"
                account == null || state == null || !account.sync.snapshot.operationsSynced ||
                    state.totalRub.signum() <= 0 || state.holdings.any { it.pieces.signum() <= 0 || it.valueRub.signum() < 0 } ||
                    sheet.accounts.none { it.ref == ref && it.issues.isEmpty() && it.snapshotDate == sheet.date } -> "ACCOUNT"
                else -> null
            }
            if (block != null) {
                rows += draft.copy(blocks = setOf(block))
                continue
            }
            val candidate = resolve(requireNotNull(account), request, idea, draft, order)
            if (candidate == null) rows += draft.copy(blocks = setOf("PRICE"))
            else candidates += candidate
        }
        if (candidates.isEmpty()) continue
        val snapshot = requireNotNull(account).sync.snapshot
        val contexts = candidates.associate { it.draft.uid to it.local }
        val portfolio = requireNotNull(state)
        // Conditional proceeds cannot fund another decision or free concentration limits in advance.
        val independent = candidates.filterNot { it.levels?.min != null && it.proposal.trade.side == TradeSide.SELL }
        val caps = if (independent.size == candidates.size || independent.none { it.proposal.trade.side == TradeSide.BUY })
            emptyMap() else TradePlan.validate(sheet.date, policy, portfolio, contexts, independent.map { it.proposal })
            .decisions.filter { it.proposal.trade.side == TradeSide.BUY && it.outcome != null }
            .associate { it.proposal.trade.uid to requireNotNull(it.outcome).lots }
        val checked = TradePlan.validate(sheet.date, policy, portfolio, contexts, candidates.map { item ->
            val proposal = item.proposal
            caps[item.draft.uid]?.let { proposal.copy(trade = proposal.trade.copy(lots = it)) } ?: proposal
        })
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
                item.levels)
            rows += item.draft.copy(blocks = emptySet(), trade = terms, evidence = (item.draft.evidence + item.index.id).distinct())
        }
    }
    val reserved = (rows.map { it.uid } + active.map { it.draft.uid }).toSet()
    return copy(recommendations = rows.distinctBy { it.uid } + bondWatch().filterNot { it.uid in reserved },
        tradeNotices = notices, tradeCloses = closes, tradeTriggers = triggers)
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
    val index = request.facts.singleOrNull {
        it.metric == FactMetric.INDEX_CLOSE && it.source == FactSource.MOEX_ISS &&
            it.dimension == (if (bond) "RGBITR" else "MCFTR") && it.date == MarketCalendar.expectedCloseDate(sheet.capturedAt)
    } ?: return null
    val benchmark = index.value as? FactValue.Decimal ?: return null
    if (benchmark.unit != FactUnit.POINTS || benchmark.amount.signum() <= 0) return null
    val evidence = request.facts.filter { it.date == sheet.date && it.metric !in setOf(
        FactMetric.EFFECTIVE_DATE, FactMetric.RATE_UP_1PP, FactMetric.EVENT_AMOUNT) }.associate {
        it.id to TradeEvidence(it.date, it.metric == FactMetric.BOND_YIELD && it.instrumentRef == idea.instrumentRef &&
            it.source == FactSource.MOEX_ISS && bond)
    }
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
    val valuation = idea.valuation?.evidence.orEmpty().toSet().takeIf { ids ->
        request.facts.any { it.id in ids && it.metric == FactMetric.CURVE_YIELD && it.date == sheet.date }
    }.orEmpty()
    val proposal = TradeProposal(trade, idea.maxBudgetRub, idea.confidence, idea.validUntil,
        (idea.business.evidence + idea.reason.evidence + idea.valuation?.evidence.orEmpty()).toSet(),
        (idea.counterArgument.evidence + idea.uncertainty.evidence).toSet(), valuation)
    return Candidate(draft, proposal, local, index, 4 + order, reference, levels)
}
