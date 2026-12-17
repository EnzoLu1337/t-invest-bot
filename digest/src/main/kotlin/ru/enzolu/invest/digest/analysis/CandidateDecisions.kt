package ru.enzolu.invest.digest.analysis

import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.CandidateReview
import ru.enzolu.invest.domain.port.DailyHeadlines
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.domain.port.IdeaCase
import ru.enzolu.invest.domain.port.IdeaKind
import ru.enzolu.invest.domain.port.IdeaRisk
import ru.enzolu.invest.domain.port.IdeaSupport
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.Ttm

/** Offline research only. Never promote these outcomes to recommendations or manual watches. */
internal sealed interface CandidateDecision {
    enum class Watch : CandidateDecision { PROFIT_AND_PE, POSITIVE_SPREAD, LOWER_FEE, FUND_LIQUIDITY }
    enum class Defer : CandidateDecision {
        AMBIGUOUS, MISSING_QUOTE, CONTESTED, MISSING_NEWS, PARTIAL_NEWS, MISSING_PROFIT, LOSS, NEGATIVE_EBITDA,
        NEGATIVE_FCF, ISSUER_LOSS, NO_PE_DISCOUNT, LONG_DURATION, NO_SPREAD, MISSING_FEE,
    }
    data class Excluded(val review: CandidateReview) : CandidateDecision
}

internal class CandidateDecisions(
    private val reviews: ReviewState,
    private val news: DailyHeadlines?,
    private val horizonYears: Int,
    private val shares: List<ScreenCandidate>,
    private val bonds: List<BondCandidate>,
    private val funds: List<FundCandidate>,
) {
    private val occurrences = (shares.map { it.uid } + bonds.map { it.uid } + funds.map { it.listing.uid })
        .groupingBy { it }.eachCount()

    fun evaluate(item: ReviewTarget, facts: CandidateFacts): CandidateDecision {
        require(item.uid == facts.uid)
        if (occurrences[item.uid] != 1) return CandidateDecision.Defer.AMBIGUOUS
        val review = reviews.match(item) ?: return CandidateDecision.Defer.MISSING_QUOTE
        if (review.reason != null) return CandidateDecision.Excluded(review)
        if (facts.findings.values.any { it.verification == Verification.CONTESTED })
            return CandidateDecision.Defer.CONTESTED
        if (news == null) return CandidateDecision.Defer.MISSING_NEWS
        if (news.page.partial) return CandidateDecision.Defer.PARTIAL_NEWS

        shares.singleOrNull { it.uid == item.uid }?.let { return share(it, facts) }
        bonds.singleOrNull { it.uid == item.uid }?.let {
            return when {
                it.durationDays > horizonYears * 365L -> CandidateDecision.Defer.LONG_DURATION
                it.spread.signum() <= 0 -> CandidateDecision.Defer.NO_SPREAD
                else -> CandidateDecision.Watch.POSITIVE_SPREAD
            }
        }
        val fund = funds.single { it.listing.uid == item.uid }
        return when {
            fund.listing.fee == null -> CandidateDecision.Defer.MISSING_FEE
            fund.lowerFee -> CandidateDecision.Watch.LOWER_FEE
            else -> CandidateDecision.Watch.FUND_LIQUIDITY
        }
    }

    private fun share(item: ScreenCandidate, facts: CandidateFacts): CandidateDecision = when {
        Ttm.PROFIT in facts.negative -> CandidateDecision.Defer.LOSS
        Ttm.EBITDA in facts.negative -> CandidateDecision.Defer.NEGATIVE_EBITDA
        Ttm.FCF in facts.negative -> CandidateDecision.Defer.NEGATIVE_FCF
        facts.report?.figures?.get(Indicator.PROFIT)?.value?.signum() == -1 -> CandidateDecision.Defer.ISSUER_LOSS
        facts.figures?.amounts?.get(Ttm.PROFIT) == null -> CandidateDecision.Defer.MISSING_PROFIT
        item.pe.signum() <= 0 || item.pe >= item.median -> CandidateDecision.Defer.NO_PE_DISCOUNT
        else -> CandidateDecision.Watch.PROFIT_AND_PE
    }

    /** The model may narrow the local watch set, never promote a blocked candidate. */
    fun forAdvisor(item: ReviewTarget, facts: CandidateFacts): IdeaCase? {
        val watch = evaluate(item, facts) as? CandidateDecision.Watch ?: return null
        return when (watch) {
            CandidateDecision.Watch.PROFIT_AND_PE -> {
                val share = shares.single { it.uid == item.uid }
                val profit = facts.report?.figures?.get(Indicator.PROFIT)
                val change = profit?.prior?.let { profit.value.compareTo(it) }
                IdeaCase(IdeaKind.SHARE, buildSet {
                    add(IdeaSupport.PE_DISCOUNT)
                    add(IdeaSupport.TTM_PROFIT)
                    if (facts.figures?.amounts?.get(Ttm.FCF)?.amount?.signum() == 1) add(IdeaSupport.POSITIVE_FCF)
                    if (change == 1) add(IdeaSupport.PROFIT_GROWTH)
                }, buildSet {
                    add(IdeaRisk.EARNINGS_CYCLE)
                    if (facts.report == null) add(IdeaRisk.NO_ISSUER_REPORT)
                    if (change == -1) add(IdeaRisk.PROFIT_DECLINE)
                    if ("DRAWDOWN" in share.reasons) add(IdeaRisk.DRAWDOWN)
                })
            }
            CandidateDecision.Watch.POSITIVE_SPREAD -> {
                val bond = bonds.single { it.uid == item.uid }
                IdeaCase(if (bond.government) IdeaKind.SOVEREIGN_BOND else IdeaKind.CORPORATE_BOND,
                    setOf(IdeaSupport.YIELD_PREMIUM, IdeaSupport.DURATION_FITS),
                    setOf(IdeaRisk.RATE_CHANGE, if (bond.government) IdeaRisk.REINVESTMENT else IdeaRisk.CREDIT))
            }
            CandidateDecision.Watch.LOWER_FEE, CandidateDecision.Watch.FUND_LIQUIDITY ->
                IdeaCase(IdeaKind.FUND, buildSet {
                    add(IdeaSupport.LIQUIDITY)
                    if (watch == CandidateDecision.Watch.LOWER_FEE) add(IdeaSupport.LOW_FEE)
                }, setOf(IdeaRisk.TRACKING, IdeaRisk.TOTAL_COST))
        }
    }
}
