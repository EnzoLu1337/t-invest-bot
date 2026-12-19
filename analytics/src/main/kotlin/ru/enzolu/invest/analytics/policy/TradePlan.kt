package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.TradeSide

/** Local evidence only. Exclude stale, estimated, contested and unverified inputs before building this map. */
data class TradeEvidence(val date: LocalDate, val valuation: Boolean = false)

/** Computed from one reconciled account, never populated from a provider response. */
data class TradeContext(
    val profile: InstrumentProfile,
    val priceDate: LocalDate,
    val lastPurchase: LocalDate?,
    val beforeCatalyst: Boolean?,
    val lossFromAverage: Ratio?,
    val averagingCount: Int?,
    val thesisConfirmed: LocalDate?,
    val evidence: Map<String, TradeEvidence>,
)

data class OverrideReason(val evidence: String, val justification: String, val offset: String)

/** Trade uses the local lot size and worst-case RUB price per piece including accrued interest. */
data class TradeProposal(
    val trade: ProposedTrade,
    val maxBudgetRub: BigDecimal,
    val confidence: Confidence,
    val validUntil: LocalDate,
    val supporting: Set<String>,
    val opposing: Set<String>,
    val valuation: Set<String>,
    val overrides: Map<LimitRef, OverrideReason> = emptyMap(),
)

enum class TradeBlock {
    DUPLICATE, UNKNOWN, PRICE, SIZE, BUDGET, EXPIRED, EVIDENCE, COUNTERARGUMENT, VALUATION, CONFIDENCE,
    BUY_INTERVAL, CATALYST, AVERAGING, POLICY,
}

data class CheckedTrade(val proposal: TradeProposal, val blocks: Set<TradeBlock>, val outcome: TradeOutcome?)
data class CheckedPlan(val decisions: List<CheckedTrade>, val plan: ProFormaResult)

object TradePlan {
    /** One bad proposal must not reserve cash or suppress unrelated decisions. */
    fun validate(
        today: LocalDate, policy: InvestmentPolicy, state: PortfolioState,
        contexts: Map<InstrumentUid, TradeContext>, proposals: List<TradeProposal>,
    ): CheckedPlan {
        val counts = proposals.groupingBy { it.trade.uid }.eachCount()
        val accepted = mutableListOf<ProposedTrade>()
        val issues = proposals.map { proposal ->
            val trade = proposal.trade
            val local = contexts[trade.uid]
            when {
                counts.getValue(trade.uid) != 1 -> setOf(TradeBlock.DUPLICATE)
                local == null || local.profile.uid != trade.uid -> setOf(TradeBlock.UNKNOWN)
                else -> {
                    val evidence = local.evidence.filterValues { it.date <= today }
                    val blocks = check(today, policy, proposal, local, evidence)
                    if (blocks.isEmpty()) {
                        val allowed = proposal.overrides.filter { (ref, reason) ->
                            ref.key != LimitKey.TRANCHE_SHARE_OF_CASH && proposal.confidence == Confidence.HIGH &&
                                reason.evidence in evidence && reason.justification.isNotBlank() && reason.offset.isNotBlank()
                        }.keys
                        accepted += trade.copy(acceptedOverrides = allowed)
                    }
                    blocks
                }
            }
        }
        val result = ProForma.run(policy, state, contexts.mapValues { it.value.profile }, accepted)
        val byUid = result.outcomes.associateBy { it.trade.uid }
        return CheckedPlan(proposals.mapIndexed { index, proposal ->
            val outcome = byUid[proposal.trade.uid]
            val blocks = if (outcome?.status == TradeStatus.BLOCKED) setOf(TradeBlock.POLICY) else issues[index]
            CheckedTrade(proposal, blocks, outcome)
        }, result)
    }

    private fun check(
        today: LocalDate, policy: InvestmentPolicy, proposal: TradeProposal, local: TradeContext,
        evidence: Map<String, TradeEvidence>,
    ): Set<TradeBlock> = buildSet {
        val trade = proposal.trade
        val tactical = policy.tactical
        if (local.priceDate != today || trade.unitPriceRub.signum() <= 0) add(TradeBlock.PRICE)
        if (trade.lots <= 0 || trade.lotSize <= 0) add(TradeBlock.SIZE)
        if (proposal.validUntil < today) add(TradeBlock.EXPIRED)
        if (proposal.confidence < (tactical.minConfidence[trade.side] ?: Confidence.HIGH)) add(TradeBlock.CONFIDENCE)
        if (proposal.supporting.isEmpty() ||
            !evidence.keys.containsAll(proposal.supporting + proposal.opposing + proposal.valuation)) add(TradeBlock.EVIDENCE)
        if (proposal.opposing.isEmpty()) add(TradeBlock.COUNTERARGUMENT)
        val gross = trade.unitPriceRub * trade.lotSize.toBigDecimal() * trade.lots.toBigDecimal()
        val budget = gross * (BigDecimal.ONE + policy.limits.commissionRate.value)
        if (budget > proposal.maxBudgetRub || proposal.maxBudgetRub.signum() <= 0) add(TradeBlock.BUDGET)
        if (trade.side != TradeSide.BUY) return@buildSet
        if (proposal.valuation.none { it in proposal.supporting && evidence[it]?.valuation == true })
            add(TradeBlock.VALUATION)
        if (local.lastPurchase != null &&
            ChronoUnit.DAYS.between(local.lastPurchase, today) < tactical.stagedBuying.minDaysBetweenBuys)
            add(TradeBlock.BUY_INTERVAL)
        val catalyst = tactical.preCatalystBuy
        if (local.beforeCatalyst == null || local.beforeCatalyst &&
            (!catalyst.allowed || proposal.confidence < catalyst.minConfidence)) add(TradeBlock.CATALYST)
        val averaging = tactical.averagingDown
        val loss = local.lossFromAverage
        if (loss == null || loss > Ratio.ZERO && (
            !averaging.allowed || loss < averaging.minLossFromAvgPrice ||
                local.averagingCount == null || local.averagingCount !in 0 until averaging.maxTimesPerPosition ||
                local.thesisConfirmed == null ||
                ChronoUnit.DAYS.between(local.thesisConfirmed, today) !in 0L..averaging.thesisConfirmedWithinDays.toLong()
            )) add(TradeBlock.AVERAGING)
    }
}
