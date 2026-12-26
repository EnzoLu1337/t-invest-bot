package ru.enzolu.invest.digest.run

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.facts.DigestResearch
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.DigestRunStatus
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DeliveryFailure
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.PartStatus
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DecisionResponseCapture
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.port.DigestSender

class DigestRunnerTest {
    @Test
    fun `official digest includes dated screening as observation only in the same model call`() {
        val fixture = DigestRunFixture()
        val point = ReviewEvidence("F800001", ReviewEvidenceSource.CANDIDATE_SCREEN, fixture.date,
            "A1", "S1", "SCREEN_SCORE", 77.toBigDecimal(), ReviewCoverage.PARTIAL)
        val row = ReviewCandidate("S1", "FUND", "A1", false, listOf(point), ReviewCoverage.PARTIAL)
        fixture.input = fixture.modelEligibleInput.withReviewCandidates(listOf(row,
            row.copy(instrumentRef = "S2", code = "OTHER", accountRef = "A2",
                evidence = listOf(point.copy(id = "F800002", instrumentRef = "S2", accountRef = "A2")))))
        val requests = mutableListOf<ru.enzolu.invest.domain.digest.DecisionRequest>()
        fixture.decide = DecisionPort { request ->
            requests += request
            fun point(text: String) = EvidenceStatement(text, listOf("F800001"))
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Сумма [F1]", listOf("F1"))),
                emptyList(), emptyList(), review = listOf(ReviewDecision(ReviewAction.WATCH, "A1", "S1",
                    reason = point("Баллы отбора [F800001]"), counterArgument = point("Есть риск снижения"),
                    uncertainty = point("Нужны свежие данные")))))
        }
        fixture.renderWith = null
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(1) }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        requests.single().portfolioReview shouldBe false
        requests.single().screenedCandidates shouldBe listOf(row)
        requests.single().candidateInstrumentRefs shouldBe emptySet()
        val html = fixture.sent.joinToString("\n")
        html shouldContain "Наблюдать · FUND"
        html shouldContain "Баллы отбора 77"
        html shouldContain "Есть риск снижения"
        html shouldContain "Нужны свежие данные"
        html shouldContain "Новых проверенных рекомендаций нет."
        html shouldNotContain "F800001"
        html shouldNotContain "Покупка · FUND"
        html shouldNotContain "/review"
        html shouldNotContain "/why"
    }

    @Test
    fun `a screened observation must not present another instrument as its own risk`() {
        checkWithheldWatch(EvidenceStatement("Чужая оценка [F2]", listOf("F2")))
    }

    @Test
    fun `observation prose must not be a trade instruction`() {
        checkWithheldWatch(EvidenceStatement("Купите бумагу сейчас", listOf("F800001")))
    }

    private fun checkWithheldWatch(risk: EvidenceStatement) {
        val fixture = DigestRunFixture()
        val base = fixture.modelEligibleInput
        val other = base.sheet.facts.single().copy(id = "F2", instrumentRef = "I1",
            metric = ru.enzolu.invest.domain.digest.FactMetric.MARKET_VALUE)
        val holding = ru.enzolu.invest.domain.digest.DigestHolding("I1", "LOCAL", listOf("F2"))
        val account = base.sheet.accounts.single().copy(holdings = listOf(holding))
        val point = ReviewEvidence("F800001", ReviewEvidenceSource.CANDIDATE_SCREEN, fixture.date,
            "A1", "S1", "SCREEN_SCORE", 77.toBigDecimal(), ReviewCoverage.PARTIAL)
        val row = ReviewCandidate("S1", "FUND", "A1", false, listOf(point), ReviewCoverage.PARTIAL)
        fixture.input = base.copy(sheet = base.sheet.copy(accounts = listOf(account),
            instruments = listOf(ru.enzolu.invest.domain.digest.DigestInstrument("I1", "STOCK", "LOCAL")),
            facts = base.sheet.facts + other)).withReviewCandidates(listOf(row))
        fixture.decide = DecisionPort {
            val reason = EvidenceStatement("Результат отбора", listOf("F800001"))
            val watch = ReviewDecision(ReviewAction.WATCH, "A1", "S1", reason = reason,
                counterArgument = risk, uncertainty = reason)
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Сумма [F1]", listOf("F1"))),
                emptyList(), emptyList(), review = listOf(watch)))
        }
        fixture.renderWith = null
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(1) }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        val html = fixture.sent.joinToString("\n")
        html shouldContain "Сумма"
        html shouldNotContain "Чужая оценка"
        html shouldNotContain "Купите бумагу сейчас"
        html shouldNotContain "Наблюдать · FUND"
    }

    @Test
    fun `an oversized optional screen cannot displace the portfolio or cost a second call`() {
        val fixture = DigestRunFixture()
        val point = ReviewEvidence("F800001", ReviewEvidenceSource.CANDIDATE_SCREEN, fixture.date,
            "A1", "S1", "SCREEN_SCORE", 77.toBigDecimal(), ReviewCoverage.PARTIAL)
        val row = ReviewCandidate("S1", "FUND", "A1", false, listOf(point), ReviewCoverage.PARTIAL)
        fixture.input = fixture.modelEligibleInput.withReviewCandidates(listOf(row))
        val checked = mutableListOf<Int>()
        val sent = mutableListOf<ru.enzolu.invest.domain.digest.DecisionRequest>()
        fixture.decide = object : DecisionPort {
            override fun canIncludeScreen(request: ru.enzolu.invest.domain.digest.DecisionRequest): Boolean {
                checked += request.screenedCandidates.size
                return false
            }
            override fun decide(request: ru.enzolu.invest.domain.digest.DecisionRequest): Commentary {
                sent += request
                return Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Сумма [F1]", listOf("F1"))),
                    emptyList(), emptyList()))
            }
        }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        checked shouldBe listOf(1)
        sent.single() shouldBe fixture.modelEligibleInput.modelRequest()
    }

    @Test
    fun `official HOLD shows a local label without leaking a withheld code or inventing a trade`() {
        val fixture = DigestRunFixture()
        val base = fixture.modelEligibleInput
        val fact = base.sheet.facts.single().copy(id = "F2", instrumentRef = "I1",
            metric = ru.enzolu.invest.domain.digest.FactMetric.MARKET_VALUE)
        val holding = ru.enzolu.invest.domain.digest.DigestHolding("I1", "LOCAL", listOf("F2"))
        val instrument = ru.enzolu.invest.domain.digest.DigestInstrument("I1", "UNIT@X", "LOCAL")
        val account = base.sheet.accounts.single().copy(holdings = listOf(holding))
        fixture.input = base.copy(sheet = base.sheet.copy(instruments = listOf(instrument),
            accounts = listOf(account), facts = base.sheet.facts + fact),
            instrumentUids = mapOf("I1" to ru.enzolu.invest.domain.instrument.InstrumentUid("uid")))
        val requests = mutableListOf<ru.enzolu.invest.domain.digest.DecisionRequest>()
        fixture.decide = DecisionPort { request ->
            requests += request
            fun point(text: String) = EvidenceStatement(text, listOf("F2"))
            val hold = ReviewDecision(ReviewAction.HOLD, "A1", "I1", reason = point("Тезис сохраняется"),
                counterArgument = point("Сохраняется риск"), uncertainty = point("Оценка неполная"))
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Сумма [F1]", listOf("F1"))),
                emptyList(), emptyList(), review = listOf(hold)))
        }
        fixture.renderWith = null
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(1) }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        requests.single().instrumentCodes["I1"] shouldBe ""
        val html = fixture.sent.joinToString("\n")
        html shouldContain "Держать · UNIT@X"
        html shouldContain "Тезис сохраняется"
        html shouldNotContain "/why"
        html shouldNotContain "Покупка ·"
    }

    @Test
    fun `scheduled and manual digests explain stale input without a provider call or a previous response`() {
        val fixture = DigestRunFixture()
        val diagnostics = DigestModelDiagnostics()
        fixture.diagnostics = diagnostics
        diagnostics.record(NoCommentary.HTTP_ERROR, "HTTP status 400", fixture.now.minusSeconds(30))
        val base = fixture.modelEligibleInput
        val issues = setOf(InputIssue.STALE_PORTFOLIO)
        val account = base.sheet.accounts.single().copy(snapshotDate = fixture.date.minusDays(1), issues = issues)
        fixture.input = base.copy(sheet = base.sheet.copy(accounts = listOf(account), issues = issues, commentaryAllowed = false))
        var calls = 0
        fixture.decide = DecisionPort { calls++; error("unexpected provider call") }
        fixture.renderWith = null
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(1) }
        val runner = fixture.runner()
        runner.automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        fun checkSkip() {
            val debug = diagnostics.renderTelegram(fixture.now)
            debug shouldContain "Запрос к модели не отправлялся"
            debug shouldContain "Нет актуального снимка портфеля"
            debug shouldContain "/portfolio"
            debug shouldNotContain "HTTP status 400"
            debug shouldNotContain "Непроверенный ответ"
            fixture.sent.last() shouldContain "Запрос к модели не отправлялся"
            fixture.sent.clear()
            calls shouldBe 0
        }
        checkSkip()
        runner.manual("after-auto") shouldBe RunReply.Delivered
        checkSkip()
        diagnostics.consume(fixture.now) shouldBe null
    }

    @Test
    fun `validation failure keeps the rejected response for explicit inspection`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        fixture.diagnostics = DigestModelDiagnostics()
        fixture.decide = object : DecisionPort, DecisionResponseCapture {
            override fun decide(request: ru.enzolu.invest.domain.digest.DecisionRequest): Commentary =
                Commentary.Valid(fixture.invalidDecision)

            override fun consumeLastResponse(): String = "{\"headline\":[\"unverified\"]}"
        }

        fixture.runner().manual("diagnostic") shouldBe RunReply.Delivered
        fixture.diagnostics?.consume(fixture.now)?.response shouldBe "{\"headline\":[\"unverified\"]}"
    }

    @Test
    fun `preview research follows exact stored facts and fresh respects admission`() {
        val fixture = DigestRunFixture()
        fixture.now = fixture.now.minusSeconds(3600)
        fixture.input = fixture.modelEligibleInput
        var reads = 0
        fixture.renderWith = { input, _, _ -> listOf(input.research.lines.single()) }
        val runner = fixture.runner(manualCap = 0, research = { input ->
            reads++
            input.copy(research = DigestResearch(listOf("scan $reads")))
        })
        val delivered = mutableListOf<String>()
        fixture.sender = { html -> delivered.add(html); SendOutcome.Accepted(1) }
        runner.manual("one") shouldBe RunReply.Delivered
        runner.manual("two") shouldBe RunReply.Delivered
        reads shouldBe 1
        runner.fresh("two") shouldBe RunReply.Duplicate
        runner.fresh("three") shouldBe RunReply.Delivered
        runner.manual("four") shouldBe RunReply.Delivered
        reads shouldBe 2
        fixture.input = fixture.input.copy(sheet = fixture.input.sheet.copy(commentaryAllowed = false))
        runner.manual("five") shouldBe RunReply.Delivered
        reads shouldBe 3
        runner.testPreview("test") shouldBe RunReply.Delivered
        runner.manual("six") shouldBe RunReply.Delivered
        reads shouldBe 4
        delivered shouldBe listOf("scan 1", "scan 1", "scan 2", "scan 2", "scan 3", "scan 4", "scan 3")
        fixture.runner(manualCap = 1, research = { error("cap bypassed") }).fresh("limit") shouldBe RunReply.ManualCap
    }

    @Test
    fun `ordinary preview reuses persisted research after runner restart`() {
        val fixture = DigestRunFixture()
        fixture.now = fixture.now.minusSeconds(3600)
        fixture.input = fixture.modelEligibleInput
        var reads = 0
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(1) }
        fixture.renderWith = { input, _, _ -> listOf(input.research.lines.single()) }
        val first = fixture.runner(manualCap = 0, research = { input ->
            reads++
            input.copy(research = DigestResearch(listOf("persisted scan")))
        })

        first.manual("first") shouldBe RunReply.Delivered
        reads shouldBe 1
        val originalCapturedAt = fixture.input.sheet.capturedAt
        fixture.input = fixture.input.copy(sheet = fixture.input.sheet.copy(capturedAt = fixture.input.sheet.capturedAt.plusSeconds(60)))

        val restarted = fixture.runner(manualCap = 0, research = { error("persisted replay must avoid a new scan") })
        restarted.manual("second") shouldBe RunReply.Delivered
        reads shouldBe 1
        fixture.sent.takeLast(2) shouldBe listOf("persisted scan", "persisted scan")
        fixture.store.archives.last().researchReplay?.capturedAt shouldBe originalCapturedAt

        val fresh = fixture.runner(manualCap = 0, research = { input ->
            reads++
            input.copy(research = DigestResearch(listOf("fresh scan")))
        })
        fresh.fresh("third") shouldBe RunReply.Delivered
        reads shouldBe 2
        fixture.sent.last() shouldBe "fresh scan"
    }

    @Test
    fun `test preview builds fresh facts after unknown preview without replay or model calls`() {
        val fixture = DigestRunFixture(parts = listOf("old"))
        fixture.now = Instant.parse("2026-12-08T10:00:00Z")
        fixture.sender = { SendOutcome.Unknown }
        fixture.runner().manual("old") shouldBe RunReply.DeliveryUnknown(fixture.date)
        val original = fixture.store.runs.single()
        original.role shouldBe DigestRole.PREVIEW

        fixture.now = Instant.parse("2026-12-08T16:15:00Z")
        fixture.input = fixture.modelEligibleInput
        fixture.decide = DecisionPort { throw AssertionError("test must skip model") }
        fixture.renderWith = null
        fixture.sender = { fixture.sent += it; SendOutcome.Accepted(7) }
        val runner = fixture.runner(manualCap = 0)
        runner.testPreview("old") shouldBe RunReply.Duplicate
        runner.testPreview("test") shouldBe RunReply.Delivered
        runner.testPreview("test") shouldBe RunReply.Duplicate
        runner.manual("test") shouldBe RunReply.Duplicate
        runner.manual("another") shouldBe RunReply.DeliveryUnknown(fixture.date)
        runner.recover()

        fixture.buildCalls shouldBe 2
        fixture.store.runs.first() shouldBe original
        fixture.store.runs.last().role shouldBe DigestRole.PREVIEW
        fixture.store.runs.last().startedAt shouldBe fixture.now
        fixture.store.runs.last().status shouldBe DigestRunStatus.SENT
        fixture.sent.single().contains("Тестовая сводка") shouldBe true
        fixture.store.tryWithDate(fixture.date) { it.parts(original.id).single().status } shouldBe PartStatus.UNKNOWN
    }

    @Test
    fun `test never resumes pending delivery and counts toward manual cap`() {
        val fixture = DigestRunFixture()
        fixture.sender = { SendOutcome.RetryAfter(5) }
        fixture.runner().testPreview("one") shouldBe RunReply.Waiting
        fixture.now = fixture.now.plusSeconds(10)
        fixture.sender = { throw AssertionError("test must not resume a pending part") }
        fixture.runner().testPreview("two") shouldBe RunReply.Waiting
        fixture.sender = { SendOutcome.Accepted(7) }
        fixture.runner().recover()
        fixture.runner(manualCap = 1).testPreview("three") shouldBe RunReply.ManualCap
        fixture.buildCalls shouldBe 1
    }

    @Test
    fun `test does not bypass unknown official delivery`() {
        val fixture = DigestRunFixture()
        fixture.sender = { SendOutcome.Unknown }
        fixture.runner().manual("one") shouldBe RunReply.DeliveryUnknown(fixture.date)
        fixture.store.runs.single().role shouldBe DigestRole.OFFICIAL
        fixture.runner().testPreview("two") shouldBe RunReply.DeliveryUnknown(fixture.date)
        fixture.buildCalls shouldBe 1
    }

    @Test
    fun `interrupted send becomes unknown after recovery and blocks later parts`() {
        val fixture = DigestRunFixture(parts = listOf("first", "second"))
        fixture.sender = { throw AssertionError("process stopped") }

        shouldThrow<AssertionError> { fixture.runner().manual("1".repeat(64)) }
        fixture.sender = { throw AssertionError("must not submit another request") }
        fixture.runner().recover()

        fixture.store.runs.single().status shouldBe DigestRunStatus.DELIVERY_UNKNOWN
        fixture.store.parts.map { it.status } shouldBe listOf(PartStatus.UNKNOWN, PartStatus.PENDING)
        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.DeliveryUnknown(fixture.date)
    }

    @Test
    fun `new manual run builds once and retry resumes exact persisted parts`() {
        val fixture = DigestRunFixture(parts = listOf("one", "two"))
        var builds = 0
        fixture.build = { builds++; fixture.input }
        fixture.sender = { html ->
            fixture.sent += html
            if (html == "one") SendOutcome.Accepted(10) else SendOutcome.RetryAfter(30)
        }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Waiting
        fixture.sent shouldBe listOf("one", "two")
        fixture.now = fixture.now.plusSeconds(35)
        fixture.sender = { html ->
            fixture.sent += html
            SendOutcome.Accepted(if (html == "two") 20 else 11)
        }
        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.Delivered

        builds shouldBe 1
        fixture.sent shouldBe listOf("one", "two", "two")
        fixture.finalParts shouldBe listOf(false, true, true)
        fixture.store.parts.map { it.status } shouldBe listOf(PartStatus.SENT, PartStatus.SENT)
    }

    @Test
    fun `disabled model takes priority over ineligible input`() {
        val fixture = DigestRunFixture()
        fixture.decide = null
        fixture.renderWith = { _, _, commentary ->
            commentary shouldBe Commentary.Absent(NoCommentary.DISABLED)
            listOf("facts only")
        }
        fixture.sender = { SendOutcome.Accepted(7) }
        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Delivered
    }

    @Test
    fun `model is skipped when input has no eligible request and fallback is rendered`() {
        val fixture = DigestRunFixture()
        var modelCalls = 0
        fixture.decide = DecisionPort { modelCalls++; error("must not call model") }
        fixture.renderWith = { _, _, commentary ->
            commentary shouldBe Commentary.Absent(NoCommentary.DATA_OR_POLICY)
            listOf("facts only")
        }
        fixture.sender = { SendOutcome.Accepted(7) }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Delivered
        modelCalls shouldBe 0
        fixture.store.runs.single().status shouldBe DigestRunStatus.SENT
    }

    @Test
    fun `invalid model candidate falls back without replacing deterministic digest`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.modelEligibleInput
        fixture.decide = DecisionPort { Commentary.Valid(fixture.invalidDecision) }
        fixture.renderWith = { _, _, commentary ->
            commentary shouldBe Commentary.Absent(NoCommentary.VALIDATION_FAILED)
            listOf("deterministic")
        }
        fixture.sender = { SendOutcome.Accepted(8) }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Delivered
        fixture.store.parts.single().html shouldBe "deterministic"
    }

    @Test
    fun `provider failure becomes fallback and run still delivers`() {
        val fixture = DigestRunFixture().apply { input = modelEligibleInput }
        fixture.decide = DecisionPort { error("provider failure") }
        fixture.renderWith = { _, _, commentary ->
            commentary shouldBe Commentary.Absent(NoCommentary.PROVIDER_FAILED)
            listOf("deterministic")
        }
        fixture.sender = { SendOutcome.Accepted(8) }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Delivered
    }

    @Test
    fun `real renderer builds Russian digest parts once and resume does not rebuild`() {
        val fixture = DigestRunFixture()
        fixture.input = fixture.localizedInput
        fixture.renderWith = null
        fixture.sender = { html ->
            fixture.sent += html
            if (fixture.sent.size == 1) SendOutcome.RetryAfter(20) else SendOutcome.Accepted(9)
        }
        fixture.now = fixture.now.plus(1, ChronoUnit.SECONDS)

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Waiting
        val archivedHtml = fixture.store.parts.map { it.html }
        fixture.now = fixture.now.plusSeconds(25)
        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.Delivered

        fixture.buildCalls shouldBe 1
        fixture.store.parts.map { it.html } shouldBe archivedHtml
        archivedHtml.joinToString("\n") shouldBe fixture.render(fixture.input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))
            .joinToString("\n")
        archivedHtml.joinToString("\n").contains("12 345,67 ₽") shouldBe true
    }

    @Test
    fun `scheduled digest recovery reuses the saved evidence without another public lookup`() {
        val fixture = DigestRunFixture()
        var lookups = 0
        fixture.renderWith = null
        fixture.build = {
            val evidence = listOf("Сверка источников №${++lookups}")
            fixture.input.copy(research = DigestResearch(evidence))
        }
        fixture.sender = { fixture.sent += it; SendOutcome.RetryAfter(10) }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Waiting
        val archived = fixture.store.parts.single().html
        archived.contains("Сверка источников №1") shouldBe true
        fixture.now = fixture.now.plusSeconds(11)
        fixture.sender = { fixture.sent += it; SendOutcome.Accepted(79) }
        fixture.runner().recover()
        fixture.runner().recover()
        lookups shouldBe 1
        fixture.sent shouldBe listOf(archived, archived)
        fixture.store.parts.single().status shouldBe PartStatus.SENT
    }

    @Test
    fun `confirmed first part is not sent again after restart`() {
        val fixture = DigestRunFixture(parts = listOf("first", "second"))
        fixture.store.afterConfirm = { ordinal -> if (ordinal == 0) throw AssertionError("process stopped") }
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(31) }
        shouldThrow<AssertionError> { fixture.runner().manual("1".repeat(64)) }
        fixture.store.afterConfirm = null
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(32) }

        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.Delivered

        fixture.sent shouldBe listOf("first", "second")
        fixture.store.parts.map { it.status } shouldBe listOf(PartStatus.SENT, PartStatus.SENT)
    }

    @Test
    fun `sent official issue makes later manual request a preview`() {
        val fixture = DigestRunFixture()
        fixture.sender = { SendOutcome.Accepted(41) }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.Delivered

        fixture.store.runs.map { it.role } shouldBe listOf(DigestRole.OFFICIAL, DigestRole.PREVIEW)
    }

    @Test
    fun `changed destination fails pending delivery without another send`() {
        val fixture = DigestRunFixture(parts = listOf("one"))
        fixture.sender = { SendOutcome.RetryAfter(30) }
        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Waiting
        fixture.now = fixture.now.plusSeconds(31)
        fixture.destination = "different-owner-fingerprint"
        fixture.sender = { fixture.sent += it; SendOutcome.Accepted(42) }

        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.DeliveryFailed(fixture.date, DeliveryFailure.DESTINATION_CHANGED)
        fixture.sent shouldBe emptyList()
    }

    @Test
    fun `permanent preview failure is terminal and next manual request starts new preview`() {
        val fixture = DigestRunFixture(parts = listOf("preview"))
        fixture.calendar = TradingCalendar { MarketSession.Closed }
        fixture.sender = { SendOutcome.Rejected }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.DeliveryFailed(fixture.date, DeliveryFailure.REJECTED)
        fixture.sender = { SendOutcome.Accepted(77) }
        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.Delivered

        fixture.store.runs.map { it.status } shouldBe listOf(DigestRunStatus.DELIVERY_FAILED, DigestRunStatus.SENT)
        fixture.store.runs.map { it.role } shouldBe listOf(DigestRole.PREVIEW, DigestRole.PREVIEW)
    }

    @Test
    fun `valid snapshot comment without a baseline is passed to renderer and archived`() {
        val fixture = DigestRunFixture().apply { input = modelEligibleInput }
        val diagnostics = DigestModelDiagnostics()
        diagnostics.record(NoCommentary.DATA_OR_POLICY, "Нет снимка", fixture.now.minusSeconds(30))
        fixture.diagnostics = diagnostics
        fixture.decide = DecisionPort {
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Текущая стоимость [F1]", listOf("F1"))), emptyList(), emptyList()))
        }
        fixture.renderWith = { _, _, commentary ->
            commentary shouldBe Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Текущая стоимость [F1]", listOf("F1"))), emptyList(), emptyList()))
            listOf("validated")
        }
        fixture.sender = { SendOutcome.Accepted(78) }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Delivered

        diagnostics.consume(fixture.now) shouldBe null
        fixture.store.archives.single().promptVersion shouldBe ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
        fixture.store.archives.single().commentary shouldBe Commentary.Valid(
            DecisionSet(false, listOf(EvidenceStatement("Текущая стоимость [F1]", listOf("F1"))), emptyList(), emptyList()),
        )
    }

    @Test
    fun `retry waits until not before instant then resumes without rebuilding`() {
        val fixture = DigestRunFixture(parts = listOf("later"))
        fixture.sender = { fixture.sent += it; SendOutcome.RetryAfter(10) }
        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Waiting
        fixture.now = fixture.now.plusSeconds(9)
        fixture.runner().recover()
        fixture.store.parts.single().status shouldBe PartStatus.PENDING
        fixture.now = fixture.now.plusSeconds(1)
        fixture.now = fixture.now.plusNanos(1)
        fixture.sender = { fixture.sent += it; SendOutcome.Accepted(79) }

        fixture.runner().manual("2".repeat(64)) shouldBe RunReply.Delivered
        fixture.buildCalls shouldBe 1
        fixture.sent shouldBe listOf("later", "later")
    }

    @Test
    fun `unattempted official issue expires after its run-date delivery cutoff`() {
        val fixture = DigestRunFixture(parts = listOf("old"))
        fixture.store.seedRendered(fixture.date, fixture.now, listOf("old"), DigestRole.OFFICIAL)
        fixture.now = Instant.parse("2026-12-08T20:00:00Z")
        fixture.runner().recover()

        fixture.store.runs.single().status shouldBe DigestRunStatus.DELIVERY_FAILED
        fixture.store.runs.single().failure shouldBe DeliveryFailure.EXPIRED
        fixture.sent shouldBe emptyList()
    }

    @Test
    fun `recovery checks deadline again before sending a second resumed issue`() {
        val fixture = DigestRunFixture().apply { now = Instant.parse("2026-12-08T19:59:58Z") }
        fixture.store.seedRendered(fixture.date, fixture.now.minusSeconds(5), listOf("preview"))
        fixture.store.seedRendered(fixture.date, fixture.now.minusSeconds(4), listOf("official"), DigestRole.OFFICIAL)
        fixture.sender = { html ->
            fixture.sent += html
            fixture.clock.current = fixture.clock.current.plusSeconds(3)
            SendOutcome.Accepted(3)
        }

        fixture.runner().recover()

        fixture.sent shouldBe listOf("preview")
        fixture.store.runs.first { it.role == DigestRole.PREVIEW }.status shouldBe DigestRunStatus.SENT
        fixture.store.runs.first { it.role == DigestRole.OFFICIAL }.failure shouldBe DeliveryFailure.EXPIRED
    }

    @Test
    fun `recovery checks remaining retry window after reading subsequent parts`() {
        val fixture = DigestRunFixture()
        fixture.store.seedRendered(fixture.date, fixture.now, listOf("first", "second"))
        fixture.store.beforeReadParts = {
            if (fixture.store.parts.first().status == PartStatus.SENT) {
                fixture.clock.current = fixture.now.plusSeconds(3600)
            }
        }
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(3) }

        fixture.runner().recover()

        fixture.sent shouldBe listOf("first")
        fixture.store.runs.single().failure shouldBe DeliveryFailure.EXPIRED
    }

    @Test
    fun `recovery keeps running at exactly thirty minutes and expires just after`() {
        val fixture = DigestRunFixture()
        fixture.store.seedRunning(fixture.date, fixture.now.minusSeconds(1800))
        fixture.runner().recover()
        fixture.store.runs.single().status shouldBe DigestRunStatus.RUNNING
        fixture.now = fixture.now.plusNanos(1)
        fixture.runner().recover()
        fixture.store.runs.single().status shouldBe DigestRunStatus.FAILED
    }

    @Test
    fun `retry deadline expires at first attempt plus one hour`() {
        val fixture = DigestRunFixture(parts = listOf("retry"))
        fixture.sender = { SendOutcome.RetryAfter(3600) }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.DeliveryFailed(fixture.date, DeliveryFailure.EXPIRED)
        fixture.store.runs.single().firstAttemptAt shouldBe fixture.now
    }

    @Test
    fun `stale running record fails after thirty minutes but inflight is unknown at any age`() {
        val old = DigestRunFixture()
        old.store.seedRunning(old.date, old.now.minusSeconds(1801))
        old.now = old.now.plusSeconds(1)
        old.runner().recover()
        old.store.runs.single().status shouldBe DigestRunStatus.FAILED

        val sending = DigestRunFixture(parts = listOf("x"))
        sending.store.seedRendered(sending.date, sending.now.minusSeconds(86400), listOf("x"))
        sending.store.forcePartStatus(PartStatus.IN_FLIGHT)
        sending.runner().recover()
        sending.store.runs.single().status shouldBe DigestRunStatus.DELIVERY_UNKNOWN
    }

    @Test
    fun `date lock contention returns busy without consuming manual receipt`() {
        val fixture = DigestRunFixture()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val thread = thread {
            fixture.store.withHeldDate(fixture.date) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }
        entered.await(5, TimeUnit.SECONDS) shouldBe true
        try {
            fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Busy
            fixture.runner().automaticAttempt(DigestRunKind.SCHEDULED) shouldBe
                AutomaticAttempt(RunReply.Busy, retryAdmission = true)
            fixture.store.runs shouldBe emptyList()
            fixture.store.claims shouldBe emptyList()
        } finally {
            release.countDown()
            thread.join(5000)
        }
    }

    @Test
    fun `duplicate manual request stays duplicate after run resumed`() {
        val fixture = DigestRunFixture(parts = listOf("one"))
        fixture.sender = { SendOutcome.RetryAfter(30) }
        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Waiting
        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Duplicate
        fixture.store.runs.size shouldBe 1
    }

    @Test
    fun `duplicate update remains duplicate after another update resumes delivery`() {
        val fixture = DigestRunFixture(parts = listOf("single"))
        fixture.sender = { fixture.sent += it; SendOutcome.RetryAfter(30) }
        fixture.runner().manual("update-1") shouldBe RunReply.Waiting
        fixture.now = fixture.now.plusSeconds(31)
        fixture.sender = { fixture.sent += it; SendOutcome.Accepted(80) }
        fixture.runner().manual("update-2") shouldBe RunReply.Delivered
        fixture.runner().manual("update-1") shouldBe RunReply.Duplicate

        fixture.store.runs.size shouldBe 1
        fixture.sent shouldBe listOf("single", "single")
        fixture.store.claims shouldBe listOf(
            "e783bd7fae14ab8447de8c68f1319e1de23be0bf5d0be7df6539cc9e3ee30342",
            "11b0f89003cb6268ae07b94d9e958986b892fb7cf1d2fa23711cdd9a73a128a5",
        )
    }

    @Test
    fun `zero manual cap lets distinct requests through without disabling replay protection`() {
        val fixture = DigestRunFixture()
        val runner = fixture.runner(manualCap = 0)
        repeat(5) { runner.manual("request-$it") shouldBe RunReply.Delivered }
        runner.manual("request-4") shouldBe RunReply.Duplicate
        fixture.store.runs.size shouldBe 5
        fixture.buildCalls shouldBe 5
    }

    @Test
    fun `configured positive manual cap applies and negative values fail closed`() {
        val fixture = DigestRunFixture()
        shouldThrow<IllegalArgumentException> { fixture.runner(manualCap = -1) }
        val runner = fixture.runner(manualCap = 1)
        runner.manual("first") shouldBe RunReply.Delivered
        runner.manual("second") shouldBe RunReply.ManualCap
        fixture.buildCalls shouldBe 1
    }

    @Test
    fun `manual cap includes failed pre-render runs`() {
        val fixture = DigestRunFixture()
        fixture.build = { error("failed build") }
        repeat(3) { index ->
            fixture.runner().manual((index + 1).toString().repeat(64)) shouldBe RunReply.InternalFailure
        }
        fixture.runner().manual("4".repeat(64)) shouldBe RunReply.ManualCap
        fixture.store.runs.map { it.status } shouldBe List(3) { DigestRunStatus.FAILED }
    }

    @Test
    fun `automatic eligibility checks local boundaries and skips calendar outside window`() {
        val fixture = DigestRunFixture()
        fixture.calendar = TradingCalendar { error("calendar must not be queried") }
        fixture.now = Instant.parse("2026-12-08T16:14:59Z")
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped

        fixture.now = Instant.parse("2026-12-08T16:15:00.001Z")
        fixture.calendar = TradingCalendar { MarketSession.Trading(Instant.parse("2026-12-08T16:15:00Z")) }
        fixture.sender = { SendOutcome.Accepted(1) }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered

        fixture.now = Instant.parse("2026-12-08T19:59:59.999Z")
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped

        fixture.now = Instant.parse("2026-12-08T20:00:00Z")
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped
        fixture.store.runs.size shouldBe 1
    }

    @Test
    fun `startup catches missed issue only inside official window`() {
        val fixture = DigestRunFixture()
        fixture.now = Instant.parse("2026-12-08T16:15:00Z")
        fixture.store.seedRendered(fixture.date, fixture.now, listOf("resume"), DigestRole.OFFICIAL)
        fixture.store.forcePartStatus(PartStatus.IN_FLIGHT)
        fixture.sender = { SendOutcome.Accepted(51) }
        fixture.runner().automatic(DigestRunKind.STARTUP) shouldBe RunReply.DeliveryUnknown(fixture.date)
        fixture.store.runs.single().status shouldBe DigestRunStatus.DELIVERY_UNKNOWN
        fixture.store.runs.single().role shouldBe DigestRole.OFFICIAL
        fixture.store.events.filter { it == "recovery-dates" }.size shouldBe 1
        fixture.store.events.indexOf("recovery-dates") shouldBe 0
        fixture.store.events.indexOfFirst { it.startsWith("send:") } shouldBe -1

        val tooLate = DigestRunFixture()
        tooLate.now = Instant.parse("2026-12-08T20:00:00Z")
        tooLate.calendar = TradingCalendar { error("calendar must not be queried at 23:00") }
        tooLate.runner().automatic(DigestRunKind.STARTUP) shouldBe RunReply.Skipped
        tooLate.store.runs shouldBe emptyList()
    }

    @Test
    fun `automatic trigger skips at 19 14 59 22 59 59 and 23 00 boundaries`() {
        val before = DigestRunFixture().apply { now = Instant.parse("2026-12-08T16:14:59Z") }
        before.calendar = TradingCalendar { error("calendar must not be queried before 19:15") }
        before.runner().automatic(DigestRunKind.STARTUP) shouldBe RunReply.Skipped

        val lastSecond = DigestRunFixture().apply { now = Instant.parse("2026-12-08T19:59:59Z") }
        lastSecond.sender = { SendOutcome.Accepted(52) }
        lastSecond.runner().automatic(DigestRunKind.STARTUP) shouldBe RunReply.Delivered

        val cutoff = DigestRunFixture().apply { now = Instant.parse("2026-12-08T20:00:00Z") }
        cutoff.calendar = TradingCalendar { error("calendar must not be queried at 23:00") }
        cutoff.runner().automatic(DigestRunKind.STARTUP) shouldBe RunReply.Skipped
    }

    @Test
    fun `weekend closed and unknown sessions never admit an official run`() {
        val weekend = DigestRunFixture().apply { now = Instant.parse("2026-12-12T16:15:00Z") }
        weekend.calendar = TradingCalendar { error("calendar must not be queried on weekend") }
        weekend.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped

        listOf(MarketSession.Closed, MarketSession.Unknown,
            MarketSession.Trading(Instant.parse("2026-12-08T16:16:00Z")))
            .forEach { session ->
                val fixture = DigestRunFixture()
                fixture.calendar = TradingCalendar { session }
                fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped
                fixture.store.runs shouldBe emptyList()
            }
    }

    @Test
    fun `official slot requires same date trading close no later than scheduled time`() {
        DigestTiming.officialEligible(Instant.parse("2026-12-08T16:15:00Z"), MarketSession.Trading(Instant.parse("2026-12-08T16:15:00Z"))) shouldBe true
        DigestTiming.officialEligible(Instant.parse("2026-12-08T16:15:00Z"), MarketSession.Trading(Instant.parse("2026-12-08T16:16:00Z"))) shouldBe false
        DigestTiming.officialEligible(Instant.parse("2026-12-08T16:15:00Z"), MarketSession.Trading(Instant.parse("2026-12-07T16:00:00Z"))) shouldBe false
        DigestTiming.officialEligible(Instant.parse("2026-12-08T16:15:00Z"), MarketSession.Closed) shouldBe false
        DigestTiming.officialEligible(Instant.parse("2026-12-08T16:15:00Z"), MarketSession.Unknown) shouldBe false
    }

    @Test
    fun `a failed official render blocks further automatic model calls even after restart`() {
        val fixture = DigestRunFixture()
        var calls = 0
        fixture.input = fixture.modelEligibleInput
        fixture.decide = DecisionPort {
            calls++
            Commentary.Absent(NoCommentary.PROVIDER_FAILED)
        }
        fixture.renderWith = { _, _, _ -> error("synthetic render failure") }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.InternalFailure
        fixture.store.runs.single().status shouldBe DigestRunStatus.FAILED
        fixture.renderWith = { _, _, _ -> listOf("digest") }
        fixture.runner().automatic(DigestRunKind.STARTUP) shouldBe RunReply.Skipped
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped
        fixture.store.runs.size shouldBe 1
        calls shouldBe 1

        fixture.runner().manual("explicit retry") shouldBe RunReply.Delivered
        fixture.store.runs.last().role shouldBe DigestRole.OFFICIAL
        calls shouldBe 2
    }

    @Test
    fun `only an unknown calendar defers admission and its recovery builds a single official issue`() {
        val fixture = DigestRunFixture()
        var session: MarketSession = MarketSession.Unknown
        var queries = 0
        fixture.calendar = TradingCalendar { queries++; session }
        val runner = fixture.runner()
        runner.automaticAttempt(DigestRunKind.SCHEDULED) shouldBe AutomaticAttempt(RunReply.Skipped, retryAdmission = true)
        fixture.store.runs shouldBe emptyList()
        fixture.buildCalls shouldBe 0

        fixture.clock.current = fixture.now.plusSeconds(300)
        session = MarketSession.Trading(fixture.now.minusSeconds(900))
        runner.automaticAttempt(DigestRunKind.SCHEDULED) shouldBe AutomaticAttempt(RunReply.Delivered)
        runner.automaticAttempt(DigestRunKind.SCHEDULED) shouldBe AutomaticAttempt(RunReply.Skipped)
        queries shouldBe 2
        fixture.buildCalls shouldBe 1
        fixture.store.runs.single().role shouldBe DigestRole.OFFICIAL

        listOf(MarketSession.Closed, MarketSession.Trading(fixture.now.plusSeconds(60))).forEach { ineligible ->
            val closed = DigestRunFixture().apply { calendar = TradingCalendar { ineligible } }
            closed.runner().automaticAttempt(DigestRunKind.SCHEDULED) shouldBe AutomaticAttempt(RunReply.Skipped)
            closed.store.runs shouldBe emptyList()
        }
    }

    @Test
    fun `calendar response after cutoff cannot start an official issue`() {
        val fixture = DigestRunFixture().apply { now = Instant.parse("2026-12-08T19:59:59Z") }
        fixture.calendar = TradingCalendar {
            fixture.clock.current = fixture.now.plusSeconds(1)
            MarketSession.Trading(Instant.parse("2026-12-08T16:00:00Z"))
        }
        fixture.runner().automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Skipped
        fixture.store.runs shouldBe emptyList()
    }
}
