package ru.enzolu.invest.digest.run

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.domain.instrument.InstrumentUid

class BondWatchTest {
    private val uid = InstrumentUid("test-bond")

    private fun fixture(age: Long = 1, eligible: Boolean = true, kind: String = "OFFER"): DigestRunFixture {
        val fixture = DigestRunFixture()
        val base = fixture.modelEligibleInput
        val sheet = base.sheet
        val time = sheet.capturedAt.minusSeconds(age)
        val event = Fact("F2", FactMetric.EVENT_DATE, FactValue.Day(sheet.date.plusDays(5)),
            FactSource.MOEX_ISS, sheet.date, fetchedAt = time, accountRef = "A1", instrumentRef = "I1", dimension = kind)
        val holding = DigestHolding("I1", "TEST", listOf("F2"))
        fixture.input = base.copy(sheet = sheet.copy(
            accounts = listOf(sheet.accounts.single().copy(holdings = listOf(holding))),
            instruments = listOf(DigestInstrument("I1", "TEST", "TEST")),
            facts = sheet.facts + event, commentaryAllowed = eligible), instrumentUids = mapOf("I1" to uid))
        fixture.renderWith = null
        fixture.sender = { html -> fixture.sent.add(html); SendOutcome.Accepted(1) }
        return fixture
    }

    @Test
    fun `conflicting actions and account aliases keep both explanations without a lifecycle event`() {
        for (differentAccounts in listOf(false, true)) {
            val f = fixture(kind = "MATURITY")
            val sheet = f.input.sheet
            val second = sheet.accounts.single().copy(ref = "A2", factIds = listOf("F3"),
                holdings = listOf(DigestHolding("I1", "TEST", listOf("F4"))))
            f.input = f.input.copy(sheet = sheet.copy(accounts = sheet.accounts + second,
                facts = sheet.facts + sheet.facts.mapIndexed { index, fact -> fact.copy(id = "F${index + 3}", accountRef = "A2") }))
            fun decision(action: ReviewAction, account: String, fact: String): ReviewDecision {
                val point = EvidenceStatement("Решение по бумаге [$fact]", listOf(fact))
                return ReviewDecision(action, account, "I1", reason = point, counterArgument = point, uncertainty = point)
            }
            val decisions = listOf(decision(ReviewAction.BUY, "A1", "F2"),
                if (differentAccounts) decision(ReviewAction.BUY, "A2", "F4") else decision(ReviewAction.SELL, "A1", "F2"))
            val service = PortfolioReviewService(f.clock, f.store, { f.input }, DecisionPort {
                Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Обзор счёта [F1]", listOf("F1"))),
                    emptyList(), emptyList(), review = decisions))
            }, f.destination)
            val result = service.start(ReviewRequest(f.now, includeMarketNews = false, includeCandidates = false))
            result.status shouldBe ReviewRunStatus.SUCCEEDED
            result.decisions.map { it.accountRef to it.action } shouldBe decisions.map { it.accountRef to it.action }
            val archive = f.store.archives.single()
            archive.recommendations shouldBe emptyList()
            result.gaps.any { "TEST" in it && "противореч" in it } shouldBe true
        }
    }

    @Test
    fun `same terms are compact until review while changed dates remain explicit`() {
        val prior = fixture()
        prior.runner().manual("first") shouldBe RunReply.Delivered
        val draft = prior.store.archives.single().recommendations.single()
        fun render(day: java.time.LocalDate, old: RecommendationDraft = draft): String {
            val f = fixture()
            f.input = f.input.copy(previousRecommendations = listOf(Recommendation(old, 1, 1, null, 1, day)))
            f.runner().manual("next") shouldBe RunReply.Delivered
            return f.sent.joinToString()
        }
        render(prior.date.plusDays(2)) shouldContain "Без изменений"
        render(prior.date.plusDays(2)) shouldNotContain "Условия оферты"
        render(prior.date) shouldContain "Пересмотр"
        render(prior.date.plusDays(2), draft.copy(validUntil = prior.date.plusDays(2))) shouldContain "Дата изменилась"
    }

    @Test
    fun `upcoming offer produces a dated non-trading observation without a provider call`() {
        val f = fixture()
        f.runner().manual("offer") shouldBe RunReply.Delivered
        val item = f.store.archives.single().recommendations.single()
        f.store.archives.single().reminders shouldBe listOf(item)
        item.uid shouldBe uid
        item.action shouldBe Advice.WATCH
        item.validUntil shouldBe f.date.plusDays(5)
        item.evidence shouldBe listOf("F2")
        f.sent.joinToString() shouldContain "Условия оферты"
        f.sent.joinToString() shouldContain "13.12.2026"
    }

    @Test
    fun `previews do not publish and stale future or incomplete evidence never produces an observation`() {
        for (f in listOf(fixture(7 * 86400), fixture(-1), fixture(eligible = false), fixture(kind = "COUPON"))) {
            f.runner().manual("excluded") shouldBe RunReply.Delivered
            f.store.archives.single().recommendations shouldBe emptyList()
            f.sent.joinToString() shouldNotContain "Условия оферты"
        }
        val preview = fixture()
        preview.runner().testPreview("preview") shouldBe RunReply.Delivered
        preview.store.archives.single().recommendations shouldBe emptyList()
        preview.store.archives.single().reminders shouldBe emptyList()
        preview.sent.joinToString() shouldContain "Условия оферты"
    }
}
