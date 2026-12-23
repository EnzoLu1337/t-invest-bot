package ru.enzolu.invest.digest.review

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.Clock
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import java.math.BigDecimal
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus

class PortfolioReviewServiceTest {
    @Test
    fun `selected account facts are isolated from the model request`() {
        val fixture = DigestRunFixture()
        val first = Fact(
            "F1", FactMetric.TOTAL,
            FactValue.Decimal(BigDecimal("100"), FactUnit.MONEY, CurrencyCode.RUB),
            FactSource.TINVEST, fixture.date, accountRef = "A1",
        )
        val second = first.copy(id = "F2", accountRef = "A2")
        val accounts = listOf(
            DigestAccount("A1", BrokerAccountType.BROKERAGE, fixture.date, fixture.now, listOf("F1"), emptyList(), emptySet()),
            DigestAccount("A2", BrokerAccountType.BROKERAGE, fixture.date, fixture.now, listOf("F2"), emptyList(), emptySet()),
        )
        fixture.input = ru.enzolu.invest.digest.facts.DigestInput(
            FactSheet(fixture.date, fixture.now, accounts, emptyList(), listOf(first, second), emptySet(), emptyList(),
                fixture.modelEligibleInput.sheet.policyStatus, true),
            fixture.modelEligibleInput.policy,
            emptyMap(),
        )
        var captured: DecisionRequest? = null
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = DecisionPort { request ->
                captured = request
                Commentary.Valid(DecisionSet(
                    noMaterialChange = false,
                    headline = listOf(EvidenceStatement("Счёт наблюдается [F1]", listOf("F1"))),
                    changes = emptyList(),
                    watch = emptyList(),
                ))
            },
            destination = fixture.destination,
        )

        service.start(ru.enzolu.invest.domain.review.ReviewRequest(
            fixture.now, accountRefs = setOf("A1"), includeMarketNews = false, includeCandidates = false,
        ))

        captured!!.facts.map { it.id } shouldBe listOf("F1")
    }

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
        fixture.store.reviewReport(second.runId)?.attempt shouldBe 2
        fixture.store.runs.count { it.role == ru.enzolu.invest.domain.digest.DigestRole.REVIEW } shouldBe 2
    }

    @Test
    fun `retry reuses the same prepared evidence and candidate builder`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        var modelCalls = 0
        var candidateBuilds = 0
        var inputBuilds = 0
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { inputBuilds++; fixture.input },
            decide = DecisionPort {
                modelCalls++
                if (modelCalls == 1) Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList()))
                else Commentary.Valid(DecisionSet(
                    noMaterialChange = false,
                    headline = listOf(EvidenceStatement("Проверено [F1]", listOf("F1"))),
                    changes = emptyList(),
                    watch = emptyList(),
                ))
            },
            destination = fixture.destination,
            candidateBuilder = { _, _ -> candidateBuilds++; emptyList() },
        )

        val first = service.start(ReviewRequest(fixture.now, includeMarketNews = false, includeCandidates = false))
        first.blockedReason shouldBe "VALIDATION_FAILED"

        val second = service.retry(first.runId)

        second.status shouldBe ReviewRunStatus.SUCCEEDED
        modelCalls shouldBe 2
        candidateBuilds shouldBe 2
        inputBuilds shouldBe 1
    }

    @Test
    fun `research is not called when the review request disables market news`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        var researchCalls = 0
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = DecisionPort {
                Commentary.Valid(DecisionSet(
                    noMaterialChange = false,
                    headline = listOf(EvidenceStatement("Проверено [F1]", listOf("F1"))),
                    changes = emptyList(),
                    watch = emptyList(),
                ))
            },
            destination = fixture.destination,
            research = { researchCalls++; error("research must stay disabled") },
        )

        val result = service.start(ReviewRequest(fixture.now, includeMarketNews = false, includeCandidates = false))

        result.status shouldBe ReviewRunStatus.SUCCEEDED
        researchCalls shouldBe 0
    }

    @Test
    fun `successful review cannot be retried into a duplicate archive`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = DecisionPort {
                Commentary.Valid(DecisionSet(
                    noMaterialChange = false,
                    headline = listOf(EvidenceStatement("Проверено [F1]", listOf("F1"))),
                    changes = emptyList(),
                    watch = emptyList(),
                ))
            },
            destination = fixture.destination,
        )

        val first = service.start(ReviewRequest(fixture.now, includeMarketNews = false, includeCandidates = false))
        val retry = service.retry(first.runId)

        retry.status shouldBe ReviewRunStatus.BLOCKED
        retry.blockedReason shouldBe "REVIEW_ALREADY_SUCCEEDED"
        fixture.store.runs.count { it.role == ru.enzolu.invest.domain.digest.DigestRole.REVIEW } shouldBe 1
    }

    @Test
    fun `a new service instance reads the persisted review report`() {
        val fixture = DigestRunFixture()
        val firstService = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = null,
            destination = fixture.destination,
        )
        val first = firstService.start(ReviewRequest(fixture.now))

        val restarted = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { error("must not rebuild a persisted report") },
            decide = null,
            destination = fixture.destination,
        )

        restarted.read(first.runId) shouldBe first
        restarted.latest() shouldBe first
    }

    @Test
    fun `successful review validates once and persists a succeeded report`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        var calls = 0
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = DecisionPort {
                calls++
                Commentary.Valid(DecisionSet(
                    noMaterialChange = false,
                    headline = listOf(EvidenceStatement("Портфель наблюдается [F1]", listOf("F1"))),
                    changes = emptyList(),
                    watch = emptyList(),
                ))
            },
            destination = fixture.destination,
        )

        val result = service.start(ReviewRequest(fixture.now, includeMarketNews = false, includeCandidates = false))

        result.status shouldBe ReviewRunStatus.SUCCEEDED
        result.coverage shouldBe ReviewCoverage.UNAVAILABLE
        calls shouldBe 1
        fixture.store.reviewReport(result.runId) shouldBe result
    }

    @Test
    fun `invalid model response is retained as validation failure without a recommendation`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = DecisionPort { Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList())) },
            destination = fixture.destination,
        )

        val result = service.start(ReviewRequest(
            fixture.now, accountRefs = setOf("A1"), includeMarketNews = false, includeCandidates = false,
        ))

        result.status shouldBe ReviewRunStatus.BLOCKED
        result.blockedReason shouldBe "VALIDATION_FAILED"
        fixture.store.reviewReport(result.runId)?.decisions shouldBe emptyList()
    }

    @Test
    fun `provider failure is visible and stale portfolio blocks before model call`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        var calls = 0
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = {
                fixture.input.copy(sheet = fixture.input.sheet.copy(
                    accounts = fixture.input.sheet.accounts.map { it.copy(snapshotDate = fixture.input.sheet.date.minusDays(1)) },
                ))
            },
            decide = DecisionPort { calls++; throw IllegalStateException("provider") },
            destination = fixture.destination,
        )

        val result = service.start(ReviewRequest(
            fixture.now, accountRefs = setOf("A1"), includeMarketNews = false, includeCandidates = false,
        ))

        result.status shouldBe ReviewRunStatus.BLOCKED
        result.blockedReason shouldBe "Выбранный счёт не имеет свежего полного снимка"
        calls shouldBe 0
    }

    @Test
    fun `provider failure is retained after complete local preparation`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = DecisionPort { throw IllegalStateException("provider") },
            destination = fixture.destination,
        )

        val result = service.start(ReviewRequest(fixture.now, includeMarketNews = false, includeCandidates = false))

        result.status shouldBe ReviewRunStatus.BLOCKED
        result.blockedReason shouldBe "PROVIDER_FAILED"
    }

    @Test
    fun `candidate screening failure is persisted with the prepared evidence`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input },
            decide = null,
            destination = fixture.destination,
            candidateBuilder = { _, _ -> error("candidate-screen") },
        )

        val result = service.start(ReviewRequest(fixture.now, includeMarketNews = false, includeCandidates = false))

        result.status shouldBe ReviewRunStatus.FAILED
        result.blockedReason shouldBe "IllegalStateException"
        fixture.store.reviewReport(result.runId) shouldBe result
        fixture.store.runs.single().status shouldBe ru.enzolu.invest.domain.digest.DigestRunStatus.SENT
    }
}
