package ru.enzolu.invest.digest.review

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.DigestResearch
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.review.ReviewRequest

class ReviewResearchTest {
    @Test
    fun `only verified facts enter research bundle and withheld facts create a gap`() {
        val date = LocalDate.parse("2026-12-23")
        val verified = Fact("F1", FactMetric.INDEX_CLOSE, FactValue.Decimal("100".toBigDecimal(), FactUnit.POINTS),
            FactSource.MOEX_ISS, date)
        val withheld = Fact("F2", FactMetric.KEY_RATE, FactValue.Decimal("16".toBigDecimal(), FactUnit.PERCENT),
            FactSource.CBR, date)
        val input = DigestInput(
            FactSheet(date, Instant.parse("2026-12-23T16:00:00Z"), emptyList(), emptyList(), listOf(verified, withheld),
                emptySet(), emptyList(), ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT, true),
            null, emptyMap(),
            research = DigestResearch(emptyList(), setOf(verified), setOf(withheld)),
        )
        val result = ReviewResearch().collect(input)
        result.evidence.map { it.id } shouldBe listOf("F1")
        result.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.PARTIAL
        result.gaps.size shouldBe 1
        val feeds = ru.enzolu.invest.domain.review.ReviewNews(ru.enzolu.invest.domain.review.FeedState.RECENT,
            ru.enzolu.invest.domain.review.FeedState.UNAVAILABLE)
        val partialFeeds = input.copy(research = DigestResearch(emptyList(), setOf(verified), news = feeds))
        val report = ReviewResearch().collect(partialFeeds)
        report.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.VERIFIED
        report.gaps shouldBe listOf("Ограничена проверка новостей ЦБ")
        ReviewResearch().collect(ReviewRequest(input.sheet.capturedAt, includeMarketNews = false), partialFeeds)
            .gaps shouldBe emptyList()
        val onlyWithheld = input.copy(research = DigestResearch(listOf("Публикация"), withheld = setOf(withheld)))
        ReviewResearch().collect(onlyWithheld).coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.UNAVAILABLE
        val disabled = ReviewResearch().collect(ReviewRequest(input.sheet.capturedAt, includeMarketNews = false), input)
        disabled.gaps shouldBe emptyList()
        disabled.evidence shouldBe emptyList()
    }

    @Test
    fun `text-only research is partial and does not become a metric`() {
        val date = LocalDate.parse("2026-12-23")
        val sheet = FactSheet(date, Instant.parse("2026-12-23T16:00:00Z"), emptyList(), emptyList(), emptyList(),
            emptySet(), emptyList(), ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT, true)
        val input = DigestInput(sheet, null, emptyMap(), research = DigestResearch(listOf("Публикация без числа")))
            .withCandidateBuyContexts(emptyMap())
        val result = ReviewResearch().collect(ReviewRequest(input.sheet.capturedAt), input)
        result.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.PARTIAL
        result.gaps.single() shouldBe "Результат исследования не содержит подтверждённого структурированного показателя"
    }

    @Test
    fun `stale verified market data becomes partial coverage`() {
        val date = LocalDate.parse("2026-12-23")
        val stale = Fact("F3", FactMetric.INDEX_CLOSE, FactValue.Decimal("100".toBigDecimal(), FactUnit.POINTS),
            FactSource.MOEX_ISS, date.minusDays(4))
        val sheet = FactSheet(date, Instant.parse("2026-12-23T16:00:00Z"), emptyList(), emptyList(), listOf(stale),
            emptySet(), emptyList(), ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT, true)
        val result = ReviewResearch().collect(DigestInput(
            sheet, null, emptyMap(), research = DigestResearch(verified = setOf(stale)),
        ))

        result.evidence.single().coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.PARTIAL
        result.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.PARTIAL
        result.gaps shouldBe listOf("Некоторые исследовательские факты устарели")
    }

    @Test
    fun `missing research feed is unavailable and is visible as a gap`() {
        val date = LocalDate.parse("2026-12-23")
        val sheet = FactSheet(date, Instant.parse("2026-12-23T16:00:00Z"), emptyList(), emptyList(), emptyList(),
            emptySet(), emptyList(), ru.enzolu.invest.domain.policy.PolicyStatus.DRAFT, true)

        val result = ReviewResearch().collect(DigestInput(sheet, null, emptyMap()))

        result.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.UNAVAILABLE
        result.gaps shouldBe listOf("Проверенные исследовательские факты отсутствуют")
    }

    @Test
    fun `news coverage rejects future and stale items and distinguishes partial and empty feeds`() {
        val at = Instant.parse("2026-12-25T18:00:00Z")
        fun item(seconds: Long) = ru.enzolu.invest.domain.port.Headline(1, "sample", at.plusSeconds(seconds))
        fun feed(vararg seconds: Long, partial: Boolean = false) =
            ru.enzolu.invest.domain.port.NewsPage(seconds.map(::item), partial)
        newsState(null, at).name shouldBe "UNAVAILABLE"
        newsState(feed(), at).name shouldBe "EMPTY"
        newsState(feed(-345600), at).name shouldBe "STALE"
        newsState(feed(60), at).name shouldBe "INVALID"
        newsState(feed(-5, 60), at).name shouldBe "PARTIAL"
        newsState(feed(-5, partial = true), at).name shouldBe "PARTIAL"
        newsState(feed(-5), at).name shouldBe "RECENT"
    }

}
