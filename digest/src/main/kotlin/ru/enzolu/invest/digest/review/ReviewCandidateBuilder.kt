package ru.enzolu.invest.digest.review

import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.decision.CandidateBuyContext
import ru.enzolu.invest.digest.decision.allowsCandidate
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.decision.hasCurrentQuote
import ru.enzolu.invest.digest.decision.currentForCandidate
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.review.ReviewRequest

/** Builds account-scoped held and already admitted outside candidates. */
class ReviewCandidateBuilder {
    fun build(request: ReviewRequest, input: DigestInput): List<ReviewCandidate> {
        val allowedAccounts = request.accountRefs.takeIf { it.isNotEmpty() }
            ?: input.sheet.accounts.map { it.ref }.toSet()
        val eligibleAccounts = input.sheet.accounts.asSequence()
            .filter { it.ref in allowedAccounts && it.type != ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA }
            .filter { it.snapshotDate == input.sheet.date && it.issues.isEmpty() }
            .map { it.ref }
            .toSet()
        val facts = input.sheet.facts.associateBy { it.id }
        val held = input.sheet.accounts.asSequence()
            .filter { it.ref in eligibleAccounts }
            .flatMap { account ->
                account.holdings.asSequence().mapNotNull { holding ->
                    val instrumentRef = holding.instrumentRef ?: return@mapNotNull null
                    val code = input.sheet.instruments.firstOrNull { it.ref == instrumentRef }?.code
                        ?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val holdingFacts = holding.factIds.mapNotNull(facts::get)
                    val scopedFacts = holdingFacts
                        .filter { it.accountRef == null || it.accountRef == account.ref }
                        .filter { it.instrumentRef == null || it.instrumentRef == instrumentRef }
                    val evidence = scopedFacts.map { evidence(it, input) }
                    if (evidence.isEmpty()) null
                    else ReviewCandidate(
                        instrumentRef, code, account.ref, true, evidence, coverage(evidence),
                        attributes = buildMap {
                            put("proposedLots", "1")
                            scopedFacts.firstOrNull { it.metric == ru.enzolu.invest.domain.digest.FactMetric.CLOSE_TO }
                                ?.let { it.value as? ru.enzolu.invest.domain.digest.FactValue.Decimal }
                                ?.amount?.takeIf { it.signum() > 0 && it.scale() <= 9 }
                                ?.let { put("checkPrice", it.toPlainString()) }
                        },
                    )
                }
            }
            .toList()
        val outside = input.candidateBuyContexts.values.asSequence()
            .filter { it.binding.accountRef in eligibleAccounts }
            .filter { candidate -> outsideAllowed(candidate, input.policy) }
            .mapNotNull { candidate ->
                if (candidate.facts.any { fact ->
                        (fact.accountRef != null && fact.accountRef != candidate.binding.accountRef) ||
                            (fact.instrumentRef != null && fact.instrumentRef != candidate.binding.instrumentRef)
                    }) return@mapNotNull null
                val evidence = candidate.facts.map { evidence(it, input, ReviewEvidenceSource.CANDIDATE_SCREEN) }
                if (evidence.isEmpty()) null
                else ReviewCandidate(
                    candidate.binding.instrumentRef,
                    candidate.binding.code,
                    candidate.binding.accountRef,
                    false,
                    evidence,
                    outsideCoverage(candidate, evidence, input),
                    candidate.attributes,
                )
            }
            .toList()
        val screened = input.reviewCandidates.filter { it.accountRef in eligibleAccounts }
            .filter { candidate -> screenAllowed(candidate, input.policy) }
        val positions = held.distinctBy { it.accountRef to it.instrumentRef }
        if (!request.includeCandidates) return positions
        val heldKeys = positions.map { it.accountRef to it.instrumentRef }.toSet()
        val extras = (outside + screened).distinctBy { it.accountRef to it.instrumentRef }
            .filterNot { (it.accountRef to it.instrumentRef) in heldKeys }
            .take(request.candidateLimit)
        return positions + extras
    }

    private fun evidence(
        fact: Fact,
        input: DigestInput,
        sourceOverride: ReviewEvidenceSource? = null,
    ) = ReviewEvidence(
        id = fact.id,
        source = sourceOverride ?: when (fact.source) {
            ru.enzolu.invest.domain.digest.FactSource.TINVEST,
            ru.enzolu.invest.domain.digest.FactSource.CALC -> ReviewEvidenceSource.PORTFOLIO
            ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS,
            ru.enzolu.invest.domain.digest.FactSource.CBR -> ReviewEvidenceSource.MARKET
            ru.enzolu.invest.domain.digest.FactSource.POLICY -> ReviewEvidenceSource.POLICY
        },
        date = fact.date,
        accountRef = fact.accountRef,
        instrumentRef = fact.instrumentRef,
        metric = fact.metric.name,
        value = (fact.value as? ru.enzolu.invest.domain.digest.FactValue.Decimal)?.amount,
        coverage = when {
            input.research.withheld.any { it.id == fact.id } -> ReviewCoverage.UNAVAILABLE
            sourceOverride == ReviewEvidenceSource.CANDIDATE_SCREEN ||
                fact.metric == FactMetric.PE_RATIO || fact.metric == FactMetric.DIVIDEND_YIELD ->
                if (fact.currentForCandidate(input.sheet.date, MarketCalendar.expectedCloseDate(input.sheet.capturedAt)))
                    ReviewCoverage.VERIFIED else ReviewCoverage.PARTIAL
            fact.metric == FactMetric.CLOSE_TO ->
                if (fact.date == MarketCalendar.expectedCloseDate(input.sheet.capturedAt)) ReviewCoverage.VERIFIED
                else ReviewCoverage.PARTIAL
            fact.date < input.sheet.date.minusDays(2) -> ReviewCoverage.PARTIAL
            else -> ReviewCoverage.VERIFIED
        },
    )

    private fun coverage(evidence: List<ReviewEvidence>) = when {
        evidence.any { it.coverage == ReviewCoverage.UNAVAILABLE } -> ReviewCoverage.UNAVAILABLE
        evidence.any { it.coverage == ReviewCoverage.PARTIAL } -> ReviewCoverage.PARTIAL
        else -> ReviewCoverage.VERIFIED
    }

    private fun outsideCoverage(
        candidate: CandidateBuyContext,
        evidence: List<ReviewEvidence>,
        input: DigestInput,
    ): ReviewCoverage {
        val current = coverage(evidence)
        if (current == ReviewCoverage.UNAVAILABLE) return current
        return if (candidate.hasCurrentQuote(input.sheet.capturedAt)) current else ReviewCoverage.PARTIAL
    }

    private fun outsideAllowed(candidate: CandidateBuyContext, policy: ru.enzolu.invest.domain.policy.InvestmentPolicy?): Boolean {
        policy ?: return true
        val excluded = policy.universe.exclude.map(String::uppercase).toSet()
        if (candidate.binding.instrumentRef.uppercase() in excluded || candidate.binding.code.uppercase() in excluded) return false
        return policy.universe.allowsCandidate(candidate.instrument.type, candidate.instrument.classCode,
            candidate.instrument.qualifiedOnly)
    }

    private fun screenAllowed(candidate: ReviewCandidate, policy: ru.enzolu.invest.domain.policy.InvestmentPolicy?): Boolean {
        policy ?: return true
        val excluded = policy.universe.exclude.map(String::uppercase).toSet()
        if (candidate.instrumentRef.uppercase() in excluded || candidate.code.uppercase() in excluded) return false
        val qualified = candidate.attributes["qualifiedOnly"] == "true"
        val type = when (candidate.attributes["assetClass"]?.uppercase()) {
            "SHARE", "SHARES" -> InstrumentType.SHARE
            "BOND", "BONDS" -> InstrumentType.BOND
            "FUND", "FUNDS", "ETF" -> InstrumentType.ETF
            else -> return !qualified || policy.universe.qualifiedInvestor
        }
        return policy.universe.allowsCandidate(type, candidate.attributes["board"], qualified)
    }
}
