package ru.enzolu.invest.digest.review

import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.Fact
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
        val facts = input.sheet.facts.associateBy { it.id }
        val held = input.sheet.accounts.asSequence()
            .filter { it.ref in allowedAccounts && it.snapshotDate == input.sheet.date && it.issues.isEmpty() }
            .flatMap { account ->
                account.holdings.asSequence().mapNotNull { holding ->
                    val instrumentRef = holding.instrumentRef ?: return@mapNotNull null
                    val code = input.sheet.instruments.firstOrNull { it.ref == instrumentRef }?.code
                        ?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val evidence = holding.factIds.mapNotNull(facts::get)
                        .filter { it.accountRef == null || it.accountRef == account.ref }
                        .filter { it.instrumentRef == null || it.instrumentRef == instrumentRef }
                        .map { evidence(it, input) }
                    if (evidence.isEmpty()) null
                    else ReviewCandidate(instrumentRef, code, account.ref, true, evidence, coverage(evidence, input))
                }
            }
            .toList()
        val outside = input.candidateBuyContexts.values.asSequence()
            .filter { it.binding.accountRef in allowedAccounts }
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
                    coverage(evidence, input),
                )
            }
            .toList()
        val screened = input.reviewCandidates.filter { it.accountRef in allowedAccounts }
        return (held + outside + screened)
            .distinctBy { it.accountRef to it.instrumentRef }
            .sortedWith(compareByDescending<ReviewCandidate> { it.held }.thenBy { it.accountRef }.thenBy { it.code })
            .take(request.candidateLimit.coerceAtLeast(held.size))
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
            fact.date < input.sheet.date.minusDays(2) -> ReviewCoverage.PARTIAL
            else -> ReviewCoverage.VERIFIED
        },
    )

    private fun coverage(evidence: List<ReviewEvidence>, input: DigestInput) = when {
        evidence.any { it.coverage == ReviewCoverage.UNAVAILABLE } -> ReviewCoverage.UNAVAILABLE
        evidence.any { it.coverage == ReviewCoverage.PARTIAL } -> ReviewCoverage.PARTIAL
        else -> ReviewCoverage.VERIFIED
    }
}
