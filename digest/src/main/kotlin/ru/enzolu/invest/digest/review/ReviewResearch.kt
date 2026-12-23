package ru.enzolu.invest.digest.review

import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.reviewFacts
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactSource
import java.time.LocalDate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource

data class ReviewResearchBundle(
    val evidence: List<ReviewEvidence>,
    val coverage: ReviewCoverage,
    val gaps: List<String>,
)

/** Projects only verified research observations into the review contract. */
class ReviewResearch {
    fun collect(input: DigestInput): ReviewResearchBundle =
        collect(ru.enzolu.invest.domain.review.ReviewRequest(input.sheet.capturedAt), input)

    fun collect(request: ru.enzolu.invest.domain.review.ReviewRequest, input: DigestInput): ReviewResearchBundle {
        val candidateIds = if (request.includeCandidates) input.candidateBuyContexts.values
            .flatMap { it.facts }.map { it.id }.toSet() else emptySet()
        val verified = input.reviewFacts(request.includeCandidates)
            .filter { it.id.matches(Regex("F[0-9]{1,15}")) }
            .sortedBy { it.id }
        val withheld = input.research.withheld
        val evidence = verified.map { fact ->
            toEvidence(
                fact,
                if (fact.id in candidateIds) ReviewEvidenceSource.CANDIDATE_SCREEN else fact.source.reviewSource(),
                input.sheet.date,
            )
        }
        val coverage = when {
            verified.isEmpty() && withheld.isEmpty() && input.research.lines.isEmpty() -> ReviewCoverage.UNAVAILABLE
            verified.isEmpty() && withheld.isNotEmpty() -> ReviewCoverage.UNAVAILABLE
            withheld.isNotEmpty() || evidence.any { it.coverage == ReviewCoverage.PARTIAL } ||
                input.research.lines.isNotEmpty() && verified.isEmpty() -> ReviewCoverage.PARTIAL
            else -> ReviewCoverage.VERIFIED
        }
        val gaps = buildList {
            if (withheld.isNotEmpty()) add("Некоторые исследовательские факты не прошли проверку")
            if (evidence.any { it.coverage == ReviewCoverage.PARTIAL }) add("Некоторые исследовательские факты устарели")
            if (input.research.lines.isNotEmpty() && verified.isEmpty())
                add("Результат исследования не содержит подтверждённого структурированного показателя")
            if (verified.isEmpty() && withheld.isEmpty() && input.research.lines.isEmpty())
                add("Проверенные исследовательские факты отсутствуют")
        }
        return ReviewResearchBundle(evidence, coverage, gaps)
    }

    private fun toEvidence(fact: Fact, source: ReviewEvidenceSource, asOf: LocalDate): ReviewEvidence = ReviewEvidence(
        id = fact.id,
        source = source,
        date = fact.date,
        accountRef = fact.accountRef,
        instrumentRef = fact.instrumentRef,
        metric = fact.metric.name,
        value = (fact.value as? ru.enzolu.invest.domain.digest.FactValue.Decimal)?.amount,
        coverage = if (fact.date < asOf.minusDays(2)) ReviewCoverage.PARTIAL else ReviewCoverage.VERIFIED,
    )
}

private fun FactSource.reviewSource() = when (this) {
    FactSource.TINVEST, FactSource.CALC -> ReviewEvidenceSource.PORTFOLIO
    FactSource.MOEX_ISS, FactSource.CBR -> ReviewEvidenceSource.MARKET
    FactSource.POLICY -> ReviewEvidenceSource.POLICY
}
