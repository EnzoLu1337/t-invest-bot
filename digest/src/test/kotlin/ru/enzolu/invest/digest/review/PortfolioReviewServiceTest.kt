package ru.enzolu.invest.digest.review

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.Clock
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus

class PortfolioReviewServiceTest {
    @Test
    fun `blocked review is persisted as a separate sent review run`() {
        val fixture = DigestRunFixture()
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = null,
            destination = fixture.destination,
        )

        val result = service.start(ReviewRequest(fixture.now))

        result.status shouldBe ReviewRunStatus.BLOCKED
        result.coverage shouldBe ReviewCoverage.UNAVAILABLE
        fixture.store.runs.single().role shouldBe ru.enzolu.invest.domain.digest.DigestRole.REVIEW
        fixture.store.runs.single().kind shouldBe ru.enzolu.invest.domain.digest.DigestRunKind.REVIEW
        fixture.store.runs.single().status shouldBe ru.enzolu.invest.domain.digest.DigestRunStatus.SENT
    }

    @Test
    fun `retry reuses cached input and creates a second review run`() {
        val fixture = DigestRunFixture()
        var builds = 0
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { builds++; fixture.input },
            decide = null,
            destination = fixture.destination,
        )
        val first = service.start(ReviewRequest(fixture.now))
        val second = service.retry(first.runId)

        builds shouldBe 1
        second.runId shouldBe 2L
        second.attempt shouldBe 2
        fixture.store.runs.count { it.role == ru.enzolu.invest.domain.digest.DigestRole.REVIEW } shouldBe 2
    }
}
