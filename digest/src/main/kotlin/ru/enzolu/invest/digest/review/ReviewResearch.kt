package ru.enzolu.invest.digest.review

import java.time.Instant
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.domain.digest.FactMetric
import java.time.LocalDate
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.reviewFacts
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.review.FeedState
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.time.moscowDate

/** Availability is measured locally. Headlines never serve as verified facts. */
internal fun newsState(page: NewsPage?, at: Instant): FeedState {
    if (page == null) return FeedState.UNAVAILABLE
    if (page.partial) return FeedState.PARTIAL
    if (page.items.isEmpty()) return FeedState.EMPTY
    val usable = page.items.filter { it.publishedAt <= at && it.title.isNotBlank() }
    return when {
        usable.isEmpty() -> FeedState.INVALID
        usable.size < page.items.size -> FeedState.PARTIAL
        usable.none { it.publishedAt.moscowDate() >= at.moscowDate().minusDays(2) } -> FeedState.STALE
        else -> FeedState.RECENT
    }
}

data class ReviewResearchBundle(
    val evidence: List<ReviewEvidence>,
    val coverage: ReviewCoverage,
    val gaps: List<String>,
    val marketNewsEnabled: Boolean = true,
    val news: ru.enzolu.invest.domain.review.ReviewNews? = null,
    val candidatesRequested: Boolean? = null,
)

/** Projects only verified research observations into the review contract. */
class ReviewResearch {
    fun collect(input: DigestInput): ReviewResearchBundle =
        collect(ru.enzolu.invest.domain.review.ReviewRequest(input.sheet.capturedAt), input)

    fun collect(request: ru.enzolu.invest.domain.review.ReviewRequest, input: DigestInput): ReviewResearchBundle {
        if (!request.includeMarketNews) return ReviewResearchBundle(
            emptyList(), ReviewCoverage.UNAVAILABLE, emptyList(), false, candidatesRequested = request.includeCandidates,
        )
        // Screen facts belong to candidate cards and cannot establish independent market coverage.
        val withheld = input.research.withheld
        val verified = input.reviewFacts(includeCandidates = false)
            .filter { it !in withheld && it.accountRef == null && it.instrumentRef == null &&
                it.source.reviewSource() == ReviewEvidenceSource.MARKET && it.id.matches(Regex("F[0-9]{1,15}")) }
            .sortedBy { it.id }
        val evidence = verified.map { toEvidence(it, ReviewEvidenceSource.MARKET, input.sheet.date) }
        val coverage = when {
            verified.isEmpty() && withheld.isEmpty() && input.research.lines.isEmpty() -> ReviewCoverage.UNAVAILABLE
            verified.isEmpty() && withheld.isNotEmpty() -> ReviewCoverage.UNAVAILABLE
            withheld.isNotEmpty() || evidence.any { it.coverage == ReviewCoverage.PARTIAL } ||
                input.research.lines.isNotEmpty() && verified.isEmpty() -> ReviewCoverage.PARTIAL
            else -> ReviewCoverage.VERIFIED
        }
        val gaps = buildList {
            addAll(input.research.fxGaps)
            input.research.news?.let { news ->
                val incomplete = setOf(FeedState.PARTIAL, FeedState.UNAVAILABLE, FeedState.INVALID, FeedState.STALE)
                if (news.exchange in incomplete) add("Ограничена проверка новостей Мосбиржи")
                if (news.centralBank in incomplete) add("Ограничена проверка новостей ЦБ")
            }
            withheld.filter { it.metric != FactMetric.FX || input.research.fxGaps.isEmpty() }
                .map { it.marketLabel() + " не подтверждён" }.distinct().take(3).forEach(::add)
            verified.filter { it.date < input.sheet.date.minusDays(2) }
                .map { it.marketLabel() + " устарел" }.distinct().take(3).forEach(::add)
            if (verified.isEmpty()) {
                val day = input.sheet.date.format(ownerDate)
                val prefix = if (input.research.lines.isNotEmpty()) "Есть текст обзора, но нет" else "Нет"
                add("$prefix проверенных рыночных показателей за $day")
            }
        }
        return ReviewResearchBundle(evidence, coverage, gaps, news = input.research.news,
            candidatesRequested = request.includeCandidates)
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

private val ownerDate = DateTimeFormatter.ofPattern("dd.MM.yyyy")

private fun Fact.marketLabel(): String {
    val sourceLabel = when (source) {
        FactSource.CBR -> "ЦБ"
        FactSource.MOEX_ISS -> "Мосбиржа"
        else -> "Локальные данные"
    }
    val metricLabel = when (metric) {
        FactMetric.INDEX_CLOSE -> "индекс"
        FactMetric.KEY_RATE -> "показатель ключевой ставки"
        FactMetric.FX -> "курс валюты"
        FactMetric.CURVE_YIELD -> "показатель кривой доходности"
        else -> "рыночный показатель"
    }
    return "$sourceLabel · $metricLabel за ${date.format(ownerDate)}"
}
