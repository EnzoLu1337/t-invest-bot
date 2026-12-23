package ru.enzolu.invest.domain.review

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test

class PortfolioReviewTest {
    @Test
    fun `review request bounds candidate and recommendation limits`() {
        shouldThrow<IllegalArgumentException> {
            ReviewRequest(Instant.EPOCH, candidateLimit = 31)
        }
        shouldThrow<IllegalArgumentException> {
            ReviewRequest(Instant.EPOCH, maxRecommendations = 0)
        }
    }

    @Test
    fun `review request bounds and validates account references`() {
        shouldThrow<IllegalArgumentException> {
            ReviewRequest(Instant.EPOCH, accountRefs = (1..9).map { "A$it" }.toSet())
        }
        shouldThrow<IllegalArgumentException> {
            ReviewRequest(Instant.EPOCH, accountRefs = setOf("bad account"))
        }
    }

    @Test
    fun `candidate evidence remains scoped to its account and instrument`() {
        val evidence = ReviewEvidence(
            "F1", ReviewEvidenceSource.CANDIDATE_SCREEN, LocalDate.parse("2026-12-23"),
            accountRef = "A1", instrumentRef = "I1", metric = "SCREEN_SCORE", value = BigDecimal("8"),
        )
        ReviewCandidate("I1", "SYNTH", "A1", false, listOf(evidence), ReviewCoverage.VERIFIED)
        shouldThrow<IllegalArgumentException> {
            ReviewCandidate("I1", "SYNTH", "A2", false, listOf(evidence), ReviewCoverage.VERIFIED)
        }
    }

    @Test
    fun `replacement links distinct instruments within one account`() {
        ReplacementLink("I1", "I2", "A1").accountRef shouldBe "A1"
        shouldThrow<IllegalArgumentException> { ReplacementLink("I1", "I1", "A1") }
    }
}
