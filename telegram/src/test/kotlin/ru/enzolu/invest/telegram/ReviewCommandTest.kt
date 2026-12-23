package ru.enzolu.invest.telegram

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.Clock
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.ReviewDecision

class ReviewCommandTest {
    @Test
    fun `review renders coverage and local check handoff without order language`() {
        val command = ReviewCommand({ request ->
            request.includeMarketNews shouldBe true
            PortfolioReviewReport(
                1L, request.capturedAt, ReviewRunStatus.SUCCEEDED, ReviewCoverage.PARTIAL,
                decisions = listOf(ReviewDecision(
                    ReviewAction.BUY, "A1", "CAND_1", reason = EvidenceStatement("Причина [F1]", listOf("F1")),
                    counterArgument = EvidenceStatement("Риск [F1]", listOf("F1")),
                    uncertainty = EvidenceStatement("Проверить [F1]", listOf("F1")),
                )),
                candidates = listOf(ru.enzolu.invest.domain.review.ReviewCandidate(
                    "CAND_1", "SBER", "A1", false, listOf(
                        ru.enzolu.invest.domain.review.ReviewEvidence("F1", ru.enzolu.invest.domain.review.ReviewEvidenceSource.CANDIDATE_SCREEN,
                            request.capturedAt.atZone(java.time.ZoneOffset.UTC).toLocalDate(), accountRef = "A1", instrumentRef = "CAND_1", metric = "PE_RATIO"),
                    ), ReviewCoverage.PARTIAL,
                )),
            )
        }, Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), java.time.ZoneOffset.UTC))

        val result = command.run("news candidates account A1")

        result shouldContain "Покрытие данных: PARTIAL"
        result shouldContain "/check buy SBER 1"
        result shouldNotContain "заявка отправлена"
    }
}
