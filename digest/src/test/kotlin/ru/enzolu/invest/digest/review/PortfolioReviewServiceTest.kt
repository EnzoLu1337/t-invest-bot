package ru.enzolu.invest.digest.review

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.Clock
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.LockedDigestDate
import ru.enzolu.invest.domain.port.RecommendationHistory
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
import ru.enzolu.invest.domain.review.*
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus

class PortfolioReviewServiceTest {
    @Test
    fun `screen scores come from the cited review candidate without leaking another account or missing facts`() {
        val fixture = DigestRunFixture()
        val evidence = ReviewEvidence("F800001", ReviewEvidenceSource.CANDIDATE_SCREEN,
            fixture.modelEligibleInput.sheet.date, "A1", "C1", "SCREEN_SCORE", BigDecimal("7"), ReviewCoverage.PARTIAL)
        val candidate = ReviewCandidate("C1", "TEST", "A1", false, listOf(evidence), ReviewCoverage.PARTIAL)
        val statement = EvidenceStatement("Оценка [F800001]", listOf("F800001"))
        val decision = ru.enzolu.invest.domain.digest.ReviewDecision(ReviewAction.WATCH, "A1", "C1",
            reason = statement, counterArgument = statement, uncertainty = statement)
        val report = PortfolioReviewReport(1, fixture.now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.PARTIAL,
            candidates = listOf(candidate), decisions = listOf(decision))
        fun shown(input: PortfolioReviewReport) = ru.enzolu.invest.domain.port.StoredReview(input, emptyList())
            .forDisplay().decisions.single().reason.text
        shown(report) shouldBe "Оценка 7"
        shown(report.copy(decisions = listOf(decision.copy(accountRef = "A2")))) shouldBe "Оценка нет данных"
        shown(report.copy(candidates = emptyList())) shouldBe "Оценка нет данных"
        val yield = evidence.copy(metric = "BOND_YIELD", value = BigDecimal("12.34"))
        shown(report.copy(candidates = listOf(candidate.copy(evidence = listOf(yield))))) shouldBe
            "Оценка " + ru.enzolu.invest.digest.render.RuFormat.percentValue(requireNotNull(yield.value))
    }

    @Test
    fun `partial observation archive marks missing assessment without inventing evidence or editing history`() {
        val fixture = DigestRunFixture()
        val point = ReviewEvidence("F1", ReviewEvidenceSource.PORTFOLIO, fixture.date, "A1", "I1", "VALUE")
        val held = ReviewCandidate("I1", "TEST@LOCAL", "A1", true, listOf(point), ReviewCoverage.PARTIAL)
        val statement = EvidenceStatement("Наблюдаем [F1]", listOf("F1"))
        val watch = ru.enzolu.invest.domain.digest.ReviewDecision(ReviewAction.WATCH, "A1", "I1",
            reason = statement, counterArgument = statement, uncertainty = statement)
        val rows = listOf("Только наблюдения.", "TEST@LOCAL · A2 · есть показатели для оценки покупки.")
        val saved = PortfolioReviewReport(1, fixture.now, ReviewRunStatus.SUCCEEDED, ReviewCoverage.VERIFIED,
            candidates = listOf(held), decisions = listOf(watch), tradeAssessment = rows).archiveState()
        val missing = "TEST@LOCAL · A1 · в архиве нет оценки условий покупки и продажи."
        saved.report().display.assessment shouldBe rows + missing
        saved.tradeAssessment shouldBe rows
        val complete = rows + "TEST@LOCAL · A1 · тип бумаги не подтверждён."
        saved.copy(tradeAssessment = complete).report().display.assessment shouldBe complete
        val sameCode = held.copy(instrumentRef = "I2", evidence = listOf(point.copy(id = "F2", instrumentRef = "I2")))
        val pair = saved.copy(candidates = listOf(held, sameCode), tradeAssessment = complete,
            decisions = listOf(watch, watch.copy(instrumentRef = "I2", action = ReviewAction.HOLD)))
        pair.report().display.assessment shouldBe complete +
            "TEST@LOCAL · A1 · для бумаг с этим тикером сохранены не все оценки."
        val both = complete + "TEST@LOCAL · A1 · нет свежего P/E или дивидендной доходности."
        pair.copy(tradeAssessment = both).report().display.assessment shouldBe both
        saved.copy(candidates = listOf(held, held)).report().display.assessment shouldBe rows
        saved.copy(decisions = listOf(watch.copy(accountRef = "A2"))).report().display.assessment shouldBe rows
        saved.copy(decisions = listOf(watch.copy(action = ReviewAction.BUY))).report().display.assessment shouldBe rows
        saved.copy(tradeAssessment = null).report().display.assessment shouldBe
            listOf("Условия сделок в этом архиве не сохранены.")
    }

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
        val screen = ReviewCandidate("S1", "SYN", "A1", false,
            listOf(ReviewEvidence("F800001", ReviewEvidenceSource.CANDIDATE_SCREEN, fixture.date,
                "A1", "S1", "SCREEN_SCORE")), ReviewCoverage.PARTIAL)
        fixture.input = fixture.input.withReviewCandidates(listOf(screen))
            .copy(accountRefsById = mapOf(10L to "A1", 11L to "A2"))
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
        captured.screenedCandidates shouldBe emptyList()
        captured.instrumentCodes.containsKey("S1") shouldBe false
        val runId = requireNotNull(service.latest()).runId
        service.accountId(runId, "A1", setOf(10L, 11L)) shouldBe 10L
        service.accountId(runId, "A2", setOf(10L, 11L)) shouldBe null
        service.accountId(runId, "A1", setOf(11L)) shouldBe null
        service.accountId(runId + 1, "A1", setOf(10L, 11L)) shouldBe null
    }

    @Test
    fun `blocked review is persisted as a separate sent review run`() {
        val fixture = DigestRunFixture()
        var calls = 0
        val service = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { fixture.input.copy(research = ru.enzolu.invest.digest.facts.DigestResearch(news = ru.enzolu.invest.domain.review.ReviewNews(
                ru.enzolu.invest.domain.review.FeedState.RECENT, ru.enzolu.invest.domain.review.FeedState.EMPTY))) },
            decide = DecisionPort { calls++; error("no market facts") },
            destination = fixture.destination,
        )

        val result = service.start(ReviewRequest(fixture.now))

        calls shouldBe 0
        result.display.summary(1).contains("Запрос к ИИ не отправлялся") shouldBe true
        result.status shouldBe ReviewRunStatus.BLOCKED
        result.coverage shouldBe ReviewCoverage.UNAVAILABLE
        fixture.store.runs.single().role shouldBe ru.enzolu.invest.domain.digest.DigestRole.REVIEW
        fixture.store.runs.single().kind shouldBe ru.enzolu.invest.domain.digest.DigestRunKind.REVIEW
        fixture.store.runs.single().status shouldBe ru.enzolu.invest.domain.digest.DigestRunStatus.SENT
    }

    @Test
    fun `a local preparation exception is visible after reopening and never implies a paid transport`() {
        val fixture = DigestRunFixture()
        var failed = false
        fun open() = PortfolioReviewService(
            clock = fixture.clock,
            store = fixture.store,
            build = { if (failed) error("synthetic private diagnostic") else fixture.input },
            decide = null, destination = fixture.destination,
        )
        val previous = open().start(ReviewRequest(fixture.now))
        failed = true
        val attempt = open().start(ReviewRequest(fixture.now))
        attempt.status shouldBe ReviewRunStatus.FAILED
        (attempt.runId > previous.runId) shouldBe true
        open().latest() shouldBe attempt
        open().read(attempt.runId)?.transport?.name shouldBe "NOT_REQUESTED"
        attempt.display.summary(1).contains("synthetic") shouldBe false
    }

    @Test
    fun `history read failure after a paid answer retains its safe stage without recommending a retry`() {
        val fixture = DigestRunFixture()
        var calls = 0
        fun open() = PortfolioReviewService(fixture.clock, fixture.store, { fixture.modelEligibleInput },
            DecisionPort {
                calls++
                Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Данные получены [F1]", listOf("F1"))),
                    emptyList(), emptyList()))
            }, fixture.destination, history = RecommendationHistory { _, _ ->
                error("synthetic private diagnostic")
            })
        val result = open().start(ReviewRequest(fixture.now, includeMarketNews = false))
        result.status shouldBe ReviewRunStatus.FAILED
        result.transport shouldBe ReviewTransport.RECEIVED
        result.display.summary(1).contains("историю рекомендаций") shouldBe true
        result.toString().contains("synthetic private diagnostic") shouldBe false
        result.display.summary(1).contains("повторите") shouldBe false
        result.draftPolicy shouldBe true
        result.decisions shouldBe emptyList()
        open().latest() shouldBe result
        open().canRetry(result.runId) shouldBe false
        calls shouldBe 1
    }

    @Test
    fun `a failed preflight publication is distinguishable from a preparation error`() {
        val fixture = DigestRunFixture()
        var publications = 0
        val failing = object : DigestRunStore by fixture.store {
            override fun <T : Any> tryWithDate(date: LocalDate, block: (LockedDigestDate) -> T): T? =
                fixture.store.tryWithDate(date) { locked ->
                    block(object : LockedDigestDate by locked {
                        override fun publishReview(runId: Long, archive: DigestArchive, finishedAt: Instant) {
                            if (++publications == 1) error("private storage details")
                            locked.publishReview(runId, archive, finishedAt)
                        }
                    })
                }
        }
        val service = PortfolioReviewService(fixture.clock, failing, { fixture.modelEligibleInput }, null, fixture.destination)
        val result = service.start(ReviewRequest(fixture.now, includeMarketNews = false))
        result.status shouldBe ReviewRunStatus.FAILED
        result.transport shouldBe ReviewTransport.NOT_REQUESTED
        result.display.summary(1).contains("сохранить результат ревью") shouldBe true
        result.toString().contains("private storage details") shouldBe false
        fixture.store.latestReviewReport()?.report shouldBe result
        fixture.store.runs.size shouldBe 1
    }

    @Test
    fun `preflight block cannot be retried into a second run`() {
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
        second.blockedReason shouldBe "REVIEW_INPUT_EXPIRED"
        fixture.store.runs.size shouldBe 1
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
        first.display.summary(1).contains("Ответ ИИ получен") shouldBe true
        service.canRetry(first.runId) shouldBe true

        val second = service.retry(first.runId)

        second.status shouldBe ReviewRunStatus.SUCCEEDED
        service.canRetry(first.runId) shouldBe false
        service.retry(first.runId).blockedReason shouldBe "REVIEW_INPUT_EXPIRED"
        service.latest() shouldBe second
        fixture.store.reviewReport(second.runId)?.report?.attempt shouldBe 2
        modelCalls shouldBe 2
        candidateBuilds shouldBe 2
        inputBuilds shouldBe 1
    }

    @Test
    fun `previous Moscow day cannot spend todays budget on a cached review`() {
        val fixture = DigestRunFixture()
        var calls = 0
        val service = PortfolioReviewService(fixture.clock, fixture.store, { fixture.modelEligibleInput },
            DecisionPort { calls++; Commentary.Valid(fixture.invalidDecision) }, fixture.destination)
        val first = service.start(ReviewRequest(fixture.now, includeMarketNews = false))
        service.canRetry(first.runId) shouldBe true
        fixture.clock.current = fixture.date.atTime(21, 0).toInstant(java.time.ZoneOffset.UTC)
        service.canRetry(first.runId) shouldBe false
        service.retry(first.runId).blockedReason shouldBe "REVIEW_INPUT_EXPIRED"
        service.latest() shouldBe first
        fixture.store.runs.size shouldBe 1
        calls shouldBe 1
    }

    @Test
    fun `busy retry never replaces an archived failure and a superseding run wins under the lock`() {
        val fixture = DigestRunFixture()
        var calls = 0
        fun newService() = PortfolioReviewService(fixture.clock, fixture.store, { fixture.modelEligibleInput },
            DecisionPort { calls++; Commentary.Valid(fixture.invalidDecision) }, fixture.destination)
        val service = newService()
        val request = ReviewRequest(fixture.now, includeMarketNews = false)
        val first = service.start(request)
        fixture.store.withHeldDate(fixture.date) {
            java.util.concurrent.CompletableFuture.supplyAsync { service.retry(first.runId) }
                .get(5, java.util.concurrent.TimeUnit.SECONDS).blockedReason shouldBe "REVIEW_BUSY"
        }
        service.latest() shouldBe first
        service.canRetry(first.runId) shouldBe true
        val other = newService().start(request)
        service.retry(first.runId).blockedReason shouldBe "REVIEW_INPUT_EXPIRED"
        service.latest() shouldBe other
        fixture.store.runs.size shouldBe 2
        calls shouldBe 2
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
        result.gaps shouldBe emptyList()
        result.display.coverage shouldBe "Проверка рынка и новостей отключена"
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
                it.portfolioReview shouldBe true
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
        result.analysis?.headline?.single()?.text shouldBe "Портфель наблюдается 12\u00a0345,67 ₽"
        result.decisions shouldBe emptyList()
        result.display.summary(result.attempt).contains("Черновик политики") shouldBe true
        result.display.summary(result.attempt).contains("покупка новых бумаг отключена") shouldBe true
        result.display.summary(result.attempt).contains("Предложений купить или продать нет") shouldBe true
        calls shouldBe 1
        fixture.store.reviewReport(result.runId)?.forDisplay() shouldBe result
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
        result.validationFailure?.code shouldBe "HEADLINE_COUNT"
        var calls = 0
        val restarted = PortfolioReviewService(fixture.clock, fixture.store, { error("no rebuild") },
            DecisionPort { calls++; error("no model") }, fixture.destination)
        restarted.read(result.runId) shouldBe result
        restarted.retry(result.runId).blockedReason shouldBe "REVIEW_INPUT_EXPIRED"
        calls shouldBe 0
        fixture.store.reviewReport(result.runId)?.report?.decisions shouldBe emptyList()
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
        result.blockedReason shouldBe "REVIEW_FAILED"
        fixture.store.reviewReport(result.runId)?.forDisplay() shouldBe result
        fixture.store.runs.single().status shouldBe ru.enzolu.invest.domain.digest.DigestRunStatus.SENT
    }
    @Test
    fun `text alone cannot start a model call when market checks are requested`() {
        val fixture = DigestRunFixture()
        var calls = 0
        val service = PortfolioReviewService(fixture.clock, fixture.store, { fixture.modelEligibleInput },
            DecisionPort { calls++; error("no model") }, fixture.destination,
            research = { it.copy(research = ru.enzolu.invest.digest.facts.DigestResearch(lines = listOf("Текст"))) })
        val result = service.start(ReviewRequest(fixture.now))
        calls shouldBe 0
        result.coverage shouldBe ReviewCoverage.PARTIAL
        result.status shouldBe ReviewRunStatus.BLOCKED
    }
}
