package ru.enzolu.invest.digest.decision

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.review.observationCoverage
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.TradeTerms
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.review.ReviewAction

class ReviewRecommendationAdapterTest {
    private val date = LocalDate.parse("2026-12-23")
    private val now = Instant.parse("2026-12-23T16:00:00Z")

    @Test
    fun `adapts review actions into blocked local drafts without trade terms`() {
        val input = input()
        val request = DecisionRequest(
            facts = input.sheet.facts,
            instrumentCodes = mapOf("I1" to "SBER", "I2" to "ETF"),
            policy = ru.enzolu.invest.domain.digest.PolicyContext(
                PolicyStatus.DRAFT, emptyMap(), ru.enzolu.invest.domain.money.Ratio.ZERO,
            ),
            heldInstrumentRefs = setOf("I1"),
            candidateInstrumentRefs = setOf("I2"),
        )
        val drafts = input.adaptReviewDecisions(request, listOf(
            decision(ReviewAction.SELL, "I1"),
            decision(ReviewAction.BUY, "I2"),
            decision(ReviewAction.REPLACE, "I1", "I2"),
        ))

        drafts.map { it.draft.uid.value to it.draft.action }.shouldContainExactly(
            "I1" to Advice.SELL, "I2" to Advice.BUY, "I1" to Advice.SELL, "I2" to Advice.BUY,
        )
        drafts.map { it.draft.blocks.single() } shouldBe listOf(
            "REVIEW_ACTION", "REVIEW_ACTION", "REPLACEMENT_PENDING", "REPLACEMENT_PENDING",
        )
        drafts.forEach { (accountRef, draft) ->
            accountRef shouldBe "A1"
            draft.trade shouldBe null
            draft.evidence shouldBe listOf("F1")
        }
    }

    @Test
    fun `a withheld model code needs an exact local holding and a unique instrument identity`() {
        val input = input()
        val account = input.sheet.accounts.single()
        val instrument = input.sheet.instruments.first().copy(code = "TEST@LOCAL")
        val holding = ru.enzolu.invest.domain.digest.DigestHolding("I1", "TEST", listOf("F1"))
        val local = input.copy(sheet = input.sheet.copy(
            accounts = listOf(account.copy(holdings = listOf(holding))), instruments = listOf(instrument)))
        val request = DecisionRequest(input.sheet.facts, mapOf("I1" to ""),
            ru.enzolu.invest.domain.digest.PolicyContext(PolicyStatus.DRAFT, emptyMap(), ru.enzolu.invest.domain.money.Ratio.ZERO),
            heldInstrumentRefs = setOf("I1"))
        val watch = decision(ReviewAction.WATCH, "I1")
        fun adapt(source: DigestInput) = source.adaptReviewDecisions(request, listOf(watch))
        adapt(local).single().draft.code shouldBe instrument.code
        val model = DecisionSet(false, listOf(watch.reason), emptyList(), emptyList(), review = listOf(watch))
        local.observationCoverage(model, request).single()
            .startsWith("TEST@LOCAL · A1 · тикер скрыт от ИИ, расчёт сделки недоступен · ") shouldBe true
        val repeatedHolding = account.copy(holdings = listOf(holding, holding))
        val repeated = local.copy(sheet = local.sheet.copy(accounts = listOf(repeatedHolding)))
        repeated.observationCoverage(model, request) shouldBe emptyList()
        adapt(repeated) shouldBe emptyList()
        val unheld = request.copy(heldInstrumentRefs = emptySet())
        local.observationCoverage(model, unheld.copy(instrumentCodes = emptyMap())) shouldBe emptyList()
        local.observationCoverage(model, unheld) shouldBe emptyList()
        local.observationCoverage(model.copy(review = listOf(watch.copy(accountRef = "A2"))), request) shouldBe emptyList()
        val ambiguous = local.copy(instrumentUids = mapOf("I1" to InstrumentUid("one"), "I2" to InstrumentUid("one")))
        ambiguous.observationCoverage(model, request) shouldBe emptyList()
        val blank = local.copy(sheet = local.sheet.copy(instruments = listOf(instrument.copy(code = " "))))
        blank.observationCoverage(model, request) shouldBe emptyList()
        for (action in listOf(ReviewAction.BUY, ReviewAction.SELL)) {
            val row = local.adaptReviewDecisions(request, listOf(watch.copy(action = action))).single().draft
            row.trade shouldBe null
            row.blocks shouldBe setOf("REVIEW_ACTION")
        }
        adapt(input) shouldBe emptyList()
        adapt(blank) shouldBe emptyList()
        adapt(ambiguous) shouldBe emptyList()
        local.adaptReviewDecisions(request, listOf(watch.copy(accountRef = "A2"))) shouldBe emptyList()
        local.adaptReviewDecisions(unheld, listOf(watch)) shouldBe emptyList()
        local.adaptReviewDecisions(unheld.copy(instrumentCodes = emptyMap()), listOf(watch)) shouldBe emptyList()
    }

    @Test
    fun `matching commentary yields to a single trade while incompatible trades block both orderings`() {
        val input = input()
        val request = DecisionRequest(input.sheet.facts, mapOf("I1" to "SBER"),
            ru.enzolu.invest.domain.digest.PolicyContext(PolicyStatus.DRAFT, emptyMap(), ru.enzolu.invest.domain.money.Ratio.ZERO))
        val commentary = input.adaptReviewDecisions(request, listOf(decision(ReviewAction.BUY, "I1"))).single().draft
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, BigDecimal("2000"), BigDecimal("1000"),
            BigDecimal("5000"), BigDecimal("1000"), now, "MCFTR", BigDecimal("500"),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, false, false)
        val buy = commentary.copy(trade = terms, blocks = emptySet())
        val reminder = commentary.copy(action = Advice.WATCH, blocks = emptySet(), reason = "Проверить срок")
        for (pair in listOf(listOf(buy, commentary), listOf(commentary, buy))) {
            val result = resolveRecommendations(pair, listOf(reminder))
            result.historyRows shouldBe listOf(buy)
            result.conflicts shouldBe emptySet()
        }
        for (other in listOf(buy.copy(action = Advice.SELL), buy.copy(trade = terms.copy(accountId = 2)),
            buy.copy(trade = terms.copy(accountRef = "A2")), buy.copy(trade = terms.copy(lotSize = 10)))) {
            for (pair in listOf(listOf(buy, other), listOf(other, buy))) {
                val result = resolveRecommendations(pair, listOf(reminder))
                result.historyRows shouldBe emptyList()
                result.conflicts shouldBe setOf(buy.uid)
            }
        }
        val deferred = commentary.copy(blocks = setOf("PRICE"))
        resolveRecommendations(listOf(deferred, commentary), listOf(reminder)).historyRows shouldBe listOf(deferred)
        resolveRecommendations(emptyList(), listOf(reminder)).historyRows shouldBe listOf(reminder)
    }

    private fun decision(action: ReviewAction, instrument: String, replacement: String? = null) = ReviewDecision(
        action, "A1", instrument, replacement,
        EvidenceStatement("Подтверждена причина [F1]", listOf("F1")),
        EvidenceStatement("Есть встречный риск [F1]", listOf("F1")),
        EvidenceStatement("Нужно проверить условие [F1]", listOf("F1")),
    )

    private fun input() = DigestInput(
        FactSheet(
            date, now,
            listOf(DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"), emptyList(), emptySet())),
            listOf(DigestInstrument("I1", "SBER", "Sber"), DigestInstrument("I2", "ETF", "Fund")),
            listOf(fact()), emptySet(), emptyList(), PolicyStatus.DRAFT, true,
        ),
        null,
        emptyMap(),
        instrumentUids = mapOf("I1" to InstrumentUid("I1"), "I2" to InstrumentUid("I2")),
    )

    private fun fact() = Fact(
        "F1", FactMetric.MARKET_VALUE,
        FactValue.Decimal(BigDecimal("100"), FactUnit.MONEY, CurrencyCode.RUB),
        FactSource.TINVEST, date, accountRef = "A1", instrumentRef = "I1",
    )
}
