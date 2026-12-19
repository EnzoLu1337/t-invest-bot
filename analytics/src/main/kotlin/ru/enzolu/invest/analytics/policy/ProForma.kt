package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.TradeSide

data class ProposedTrade(val uid: InstrumentUid, val side: TradeSide, val lots: Int, val lotSize: Int,
                        val unitPriceRub: BigDecimal, val priority: Int,
                        val acceptedOverrides: Set<LimitRef> = emptySet(), val instrumentType: InstrumentType? = null)
enum class TradeStatus { ACCEPTED, REDUCED, BLOCKED }
sealed interface ProFormaNote
data class ReducedToLimit(val limit: LimitRef, val level: BreachLevel) : ProFormaNote
data class OverrideUsed(val limit: LimitRef) : ProFormaNote
data class HardRuleBlock(val reason: HardRule) : ProFormaNote
enum class HardRule { FORBIDDEN_FEATURE, RATING_UNKNOWN, RATING_BELOW_MINIMUM, ILLIQUID, QUALIFIED_ONLY,
    FEATURES_UNKNOWN, FLOATER_SHARE, CORPORATE_ISSUER_SHARE, NOT_ENOUGH_CASH, MIN_CASH_AFTER_PLAN, NOTHING_TO_SELL }
data class TradeOutcome(val trade: ProposedTrade, val status: TradeStatus, val lots: Int,
                       val amountRub: BigDecimal, val notes: List<ProFormaNote>)
data class ProFormaResult(val outcomes: List<TradeOutcome>, val after: PortfolioState,
                         val cashShareAfter: Ratio, val trancheShare: Ratio?)

object ProForma {
    private val ZERO = BigDecimal.ZERO
    private val ONE = BigDecimal.ONE

    /** Single trade without overrides, including the first binding limits. */
    fun inspect(policy: InvestmentPolicy, state: PortfolioState, profile: InstrumentProfile, trade: ProposedTrade): TradeInspection {
        require(trade.acceptedOverrides.isEmpty() && profile.uid == trade.uid && trade.lots > 0 && trade.lotSize > 0 && trade.unitPriceRub.signum() > 0)
        fun evaluate(lots: Int) = run(policy, state, mapOf(trade.uid to profile), listOf(trade.copy(lots = lots)))
        if (trade.side == TradeSide.SELL) {
            val result = evaluate(trade.lots)
            val maximum = heldLots(state, trade)
            return TradeInspection(result, if (maximum == 0) result else evaluate(maximum))
        }
        if (hardRule(policy, trade.uid, profile, trade.side) != null) {
            val blocked = evaluate(trade.lots)
            return TradeInspection(blocked, blocked)
        }
        require(state.totalRub.signum() > 0 && state.holdings.all { it.valueRub.signum() >= 0 && it.pieces.signum() > 0 })
        val limits = policy.limits
        val affordable = affordableLots(state.cashRub, trade.copy(lots = Int.MAX_VALUE), policy)
        fun readings(lots: Int): List<LimitReading> {
            val after = if (lots == 0) state else apply(state, trade, lots, profile, policy)
            val rows = PolicyCheck.measurements(limits, after).filter { row ->
                when (row.rule) {
                    HardRule.FLOATER_SHARE -> BondFeature.FLOATING in profile.bondFeatures?.value.orEmpty()
                    HardRule.CORPORATE_ISSUER_SHARE -> profile.bondFeatures != null && !profile.governmentBond &&
                        row.subject == profile.issuerGroup.value
                    else -> true
                }
            }
            if (state.cashRub.signum() <= 0) return rows
            return rows + LimitReading("", fraction(tradeAmount(trade, lots, policy, true), state.cashRub),
                limits.trancheShareOfCash.soft, LimitRef(LimitKey.TRANCHE_SHARE_OF_CASH), limits.trancheShareOfCash)
        }
        // Long-only positions: buying never reduces an enforced concentration or increases free cash.
        // The floater cap only applies to purchases of floaters. Thus valid lot counts form a prefix.
        val max = largestAllowed(affordable) { lots -> readings(lots).none { it.breached } }
        val allowed = minOf(max, trade.lots)
        val maximum = evaluate(max.coerceAtLeast(1))
        check(maximum.outcomes.single().lots == max)
        val actual = if (allowed == max) maximum else evaluate(allowed)
        val requested = readings(trade.lots)
        val atMax = readings(max)
        val next = if (max == Int.MAX_VALUE) emptyList() else readings(max + 1)
        val outcome = actual.outcomes.single()
        check(outcome.lots == allowed)
        val notes = if (allowed == trade.lots) emptyList() else buildList {
            if (affordable == 0) add(HardRuleBlock(HardRule.NOT_ENOUGH_CASH))
            else for (row in requested.filter { it.breached }) {
                if (row.limit != null) add(ReducedToLimit(row.limit, BreachLevel.SOFT))
                else add(HardRuleBlock(requireNotNull(row.rule)))
            }
        }.distinct()
        val result = actual.copy(outcomes = listOf(outcome.copy(trade = trade, notes = notes,
            status = if (allowed in 1 until trade.lots) TradeStatus.REDUCED else outcome.status)))
        return TradeInspection(result, maximum, requested, if (allowed == max) atMax else requested, atMax, next,
            tradeAmount(trade, trade.lots, policy, true), max == affordable && max < Int.MAX_VALUE, before = readings(0))
    }

    /** For long-only increases, valid counts form a prefix. Never evaluate zero as a trade. */
    private inline fun largestAllowed(upper: Int, accepts: (Int) -> Boolean): Int {
        var low = 0
        var high = upper
        while (low < high) {
            val mid = low + (high - low) / 2 + 1
            if (accepts(mid)) low = mid else high = mid - 1
        }
        return low
    }

    private fun heldLots(state: PortfolioState, trade: ProposedTrade): Int = state.holdings.firstOrNull { it.uid == trade.uid }
        ?.pieces?.divideToIntegralValue(trade.lotSize.toBigDecimal())?.coerceIn(ZERO, Int.MAX_VALUE.toBigDecimal())?.toInt() ?: 0

    fun run(policy: InvestmentPolicy, state: PortfolioState, profiles: Map<InstrumentUid, InstrumentProfile>,
            trades: List<ProposedTrade>, tranchePlanOverride: Boolean = false): ProFormaResult {
        require(trades.map { it.uid }.distinct().size == trades.size) { "One decision per instrument" }
        trades.forEach { require(it.lots > 0 && it.lotSize > 0 && it.unitPriceRub.signum() > 0) }
        val initialCash = state.cashRub
        val rows = trades.mapIndexed { index, trade -> MutableOutcome(index, trade) }.toMutableList()
        val ordered = rows.sortedWith(compareBy<MutableOutcome> { it.trade.priority }.thenBy { it.index })
        var current = state
        ordered.forEach { row ->
            val trade = row.trade
            val profile = profiles[trade.uid] ?: current.holdings.firstOrNull { it.uid == trade.uid }?.profile
                ?: error("Missing profile for ${trade.uid}")
            if (trade.side == TradeSide.SELL) {
                val lots = minOf(trade.lots, heldLots(current, trade))
                if (lots == 0) {
                    row.block(HardRule.NOTHING_TO_SELL)
                } else {
                    row.accept(trade, lots, tradeAmount(trade, lots, policy, buy = false),
                        if (lots < trade.lots) TradeStatus.REDUCED else TradeStatus.ACCEPTED)
                    current = apply(current, trade, lots, profile, policy)
                }
                return@forEach
            }
            hardRule(policy, trade.uid, profile, trade.side)?.let { row.block(it); return@forEach }

            val maxAffordable = affordableLots(current.cashRub, trade, policy)
            val candidateMax = minOf(trade.lots, maxAffordable)
            var chosen = 0
            val requestedViolations = mutableListOf<LimitBreach>()
            var requestedCreditBlocks = emptyList<HardRuleBlock>()
            if (candidateMax > 0) {
                val requestedState = apply(current, trade, candidateMax, profile, policy)
                requestedViolations += limitViolations(policy, requestedState, trade.acceptedOverrides)
                requestedCreditBlocks = creditBlocks(policy, requestedState, profile)
                chosen = if (requestedViolations.isEmpty() && requestedCreditBlocks.isEmpty()) candidateMax
                else largestAllowed(candidateMax - 1) { lots ->
                    val candidate = apply(current, trade, lots, profile, policy)
                    limitViolations(policy, candidate, trade.acceptedOverrides).isEmpty() &&
                        creditBlocks(policy, candidate, profile).isEmpty()
                }
            }
            if (chosen == 0) {
                row.block(if (maxAffordable == 0) HardRule.NOT_ENOUGH_CASH else null,
                    requestedViolations.map { ReducedToLimit(it.limit, allowedLevel(it.limit, trade.acceptedOverrides)) } +
                        requestedCreditBlocks)
                return@forEach
            }
            val amount = tradeAmount(trade, chosen, policy, buy = true)
            val notes = mutableListOf<ProFormaNote>()
            notes += requestedCreditBlocks
            requestedViolations.map { ReducedToLimit(it.limit, allowedLevel(it.limit, trade.acceptedOverrides)) }.distinct().forEach(notes::add)
            PolicyCheck.check(policy, apply(current, trade, chosen, profile, policy), null)
                .filterIsInstance<LimitBreach>()
                .filter { it.actual > it.levels.soft && it.actual <= it.levels.hard && it.limit in trade.acceptedOverrides }
                .map { OverrideUsed(it.limit) }.distinct().forEach(notes::add)
            row.accept(trade, chosen, amount, if (chosen < trade.lots) TradeStatus.REDUCED else TradeStatus.ACCEPTED, notes)
            current = apply(current, trade, chosen, profile, policy)
        }

        fun rebuild(): PortfolioState = ordered.fold(state) { acc, row ->
            if (row.lots == 0) acc else apply(acc, row.trade, row.lots,
                profiles[row.trade.uid] ?: acc.holdings.first { it.uid == row.trade.uid }.profile, policy)
        }
        fun trancheShare(): Ratio? = if (initialCash.signum() <= 0) null else {
            val buys = rows.filter { it.trade.side == TradeSide.BUY }.fold(ZERO) { sum, row -> sum + row.amount }
            Ratio(buys.divide(initialCash, Ratio.SCALE, RoundingMode.HALF_EVEN))
        }
        val trancheLimit = policy.limits.trancheShareOfCash
        val trancheCap = if (tranchePlanOverride) trancheLimit.hard else trancheLimit.soft
        fun belowCashFloor(after: PortfolioState) = after.totalRub.signum() > 0 &&
            fraction(after.cashRub, after.totalRub) < policy.limits.minCashShareAfterPlan
        fun aboveTrancheCap() = trancheShare()?.let { it > trancheCap } == true

        // Distinct instruments keep sale proceeds independent of the number of purchased lots.
        // Reduce the lowest priority purchase first, then rebuild the exact portfolio with fees.
        for (row in ordered.asReversed()) {
            if (row.trade.side != TradeSide.BUY || row.lots == 0) continue
            val cashViolation = belowCashFloor(current)
            val trancheViolation = aboveTrancheCap()
            if (!cashViolation && !trancheViolation) break
            fun resize(count: Int) {
                row.lots = count
                row.amount = tradeAmount(row.trade, count, policy, buy = true)
            }
            val allowed = largestAllowed(row.lots - 1) { count ->
                resize(count)
                !aboveTrancheCap() && !belowCashFloor(rebuild())
            }
            resize(allowed)
            current = rebuild()
            row.status = if (allowed == 0) TradeStatus.BLOCKED else TradeStatus.REDUCED
            if (cashViolation) row.notes += HardRuleBlock(HardRule.MIN_CASH_AFTER_PLAN)
            if (trancheViolation) row.notes += ReducedToLimit(LimitRef(LimitKey.TRANCHE_SHARE_OF_CASH),
                if (tranchePlanOverride) BreachLevel.HARD else BreachLevel.SOFT)
        }
        val finalShare = if (current.totalRub.signum() <= 0) Ratio.ZERO else
            Ratio(current.cashRub.divide(current.totalRub, Ratio.SCALE, RoundingMode.HALF_EVEN))
        return ProFormaResult(rows.sortedBy { it.index }.map { it.result() }, current, finalShare, trancheShare())
    }

    private data class MutableOutcome(val index: Int, val trade: ProposedTrade, var status: TradeStatus = TradeStatus.BLOCKED,
                                      var lots: Int = 0, var amount: BigDecimal = ZERO,
                                      val notes: MutableList<ProFormaNote> = mutableListOf()) {
        fun block(reason: HardRule?, extra: List<ProFormaNote> = emptyList()) {
            status = TradeStatus.BLOCKED
            lots = 0
            amount = ZERO
            reason?.let { notes += HardRuleBlock(it) }
            notes += extra
        }
        fun accept(original: ProposedTrade, count: Int, value: BigDecimal, result: TradeStatus,
                   extra: List<ProFormaNote> = emptyList()) {
            status = result; lots = count; amount = value; notes += extra
        }
        fun result() = TradeOutcome(trade, status, lots, amount, notes.distinct())
    }

    private fun hardRule(policy: InvestmentPolicy, uid: InstrumentUid, profile: InstrumentProfile,
                         side: ru.enzolu.invest.domain.policy.TradeSide): HardRule? {
        if (side != ru.enzolu.invest.domain.policy.TradeSide.BUY) return null
        val isBond = profile.bondFeatures != null
        // Government bonds skip corporate-credit gates only; liquidity and qualification still apply.
        if (isBond && !profile.governmentBond &&
            profile.bondFeatures?.value.orEmpty().any { it in policy.limits.credit.forbidden }) return HardRule.FORBIDDEN_FEATURE
        // Gate order is intentional and follows §11.4: forbidden, unknown features, unknown/low rating,
        // liquidity, then qualified-investor restriction.
        if (isBond && !profile.governmentBond && !profile.bondFeaturesKnown) return HardRule.FEATURES_UNKNOWN
        if (isBond && !profile.governmentBond) {
            val rating = profile.rating?.value?.rating ?: return HardRule.RATING_UNKNOWN
            if (rating < policy.limits.credit.corporateMinRating) return HardRule.RATING_BELOW_MINIMUM
        }
        val minimum = if (isBond) policy.limits.liquidity.bondsMinAvgDailyValueRub
            else policy.limits.liquidity.sharesMinAvgDailyValueRub
        val average = profile.averageTradedValue20
        if (minimum.signum() > 0 && (average == null || average < minimum)) return HardRule.ILLIQUID
        if (!policy.universe.qualifiedInvestor && profile.qualifiedOnly) return HardRule.QUALIFIED_ONLY
        return null
    }

    private fun limitViolations(policy: InvestmentPolicy, state: PortfolioState, overrides: Set<LimitRef>): List<LimitBreach> =
        PolicyCheck.check(policy, state, null).filterIsInstance<LimitBreach>().filter { breach ->
            val cap = if (breach.limit in overrides) breach.levels.hard else breach.levels.soft
            breach.actual > cap
        }

    private fun creditBlocks(policy: InvestmentPolicy, state: PortfolioState, profile: InstrumentProfile): List<HardRuleBlock> {
        val features = profile.bondFeatures?.value ?: return emptyList()
        return PolicyCheck.check(policy, state, null).mapNotNull { deviation ->
            when {
                deviation is FloaterShareBreach && BondFeature.FLOATING in features -> HardRuleBlock(HardRule.FLOATER_SHARE)
                deviation is CorporateIssuerBreach && !profile.governmentBond &&
                    deviation.issuerGroup == profile.issuerGroup.value -> HardRuleBlock(HardRule.CORPORATE_ISSUER_SHARE)
                else -> null
            }
        }
    }

    private fun allowedLevel(limit: LimitRef, overrides: Set<LimitRef>) =
        if (limit in overrides) BreachLevel.HARD else BreachLevel.SOFT

    private fun affordableLots(cash: BigDecimal, trade: ProposedTrade, policy: InvestmentPolicy): Int {
        val oneLot = BigDecimal(trade.lotSize).multiply(trade.unitPriceRub)
            .multiply(BigDecimal.ONE + policy.limits.commissionRate.value)
        if (oneLot.signum() <= 0 || cash.signum() < 0) return 0
        return cash.divideToIntegralValue(oneLot).toBigInteger().min(java.math.BigInteger.valueOf(trade.lots.toLong())).toInt()
    }

    private fun tradeAmount(trade: ProposedTrade, lots: Int, policy: InvestmentPolicy, buy: Boolean): BigDecimal {
        if (lots == 0) return ZERO
        val gross = BigDecimal(lots).multiply(BigDecimal(trade.lotSize)).multiply(trade.unitPriceRub)
        val multiplier = if (buy) BigDecimal.ONE + policy.limits.commissionRate.value
            else BigDecimal.ONE - policy.limits.commissionRate.value
        return gross.multiply(multiplier)
    }

    private fun apply(state: PortfolioState, trade: ProposedTrade, lots: Int, profile: ru.enzolu.invest.domain.instrument.InstrumentProfile,
                      policy: InvestmentPolicy): PortfolioState {
        val gross = BigDecimal(lots).multiply(BigDecimal(trade.lotSize)).multiply(trade.unitPriceRub)
        val amount = tradeAmount(trade, lots, policy, buy = trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY)
        val old = state.holdings.firstOrNull { it.uid == trade.uid }
        val type = old?.type ?: trade.instrumentType ?: when {
            profile.bondFeatures != null -> InstrumentType.BOND
            profile.fundFocus != null -> InstrumentType.ETF
            else -> InstrumentType.SHARE
        }
        val deltaPieces = BigDecimal(lots).multiply(BigDecimal(trade.lotSize))
        val pieces = (old?.pieces ?: ZERO) + if (trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY) deltaPieces else deltaPieces.negate()
        // Execution price sets sale proceeds, not the mark of the unsold shares.
        val value = if (trade.side == TradeSide.BUY) {
            (old?.valueRub ?: ZERO) + gross
        } else if (old != null && pieces.signum() > 0) {
            (old.valueRub * pieces).divide(old.pieces, ru.enzolu.invest.analytics.math.BigMath.MC)
        } else {
            ZERO
        }
        val holdings = state.holdings.filterNot { it.uid == trade.uid } +
            if (pieces.signum() > 0) listOf(Holding(trade.uid, type, pieces, value, profile)) else emptyList()
        val cash = state.cashRub + if (trade.side == ru.enzolu.invest.domain.policy.TradeSide.BUY) amount.negate() else amount
        return PortfolioState(holdings, cash)
    }
}
