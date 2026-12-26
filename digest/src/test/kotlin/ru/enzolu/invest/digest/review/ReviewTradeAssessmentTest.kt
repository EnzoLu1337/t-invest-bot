package ru.enzolu.invest.digest.review

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.review.ReviewAction

class ReviewTradeAssessmentTest {
    private val uid = InstrumentUid("private-uid")
    private val input = DigestRunFixture().modelEligibleInput.copy(
        instrumentUids = mapOf("I1" to uid), accountRefsById = mapOf(891234L to "A1"))
    private val point = EvidenceStatement("Проверить", listOf("F1"))
    private val idea = TradeIdea("A1", "I1", TradeSide.BUY, 4, BigDecimal.TEN, Confidence.HIGH,
        input.sheet.date.plusDays(5), 60, point, point, point, point, point)
    private val action = ReviewDecision(ReviewAction.BUY, "A1", "I1", reason = point,
        counterArgument = point, uncertainty = point)
    private val model = DecisionSet(false, listOf(point), emptyList(), emptyList(), listOf(idea), listOf(action))
    private val terms = TradeTerms(4, 891234L, "A1", 4, 2, 1, BigDecimal.TEN, BigDecimal("8"),
        BigDecimal("2"), BigDecimal("3"), input.sheet.capturedAt, "IDX", BigDecimal.TEN, Confidence.HIGH,
        true, false, PriceLevels(BigDecimal("2"), BigDecimal("4"), below = BigDecimal.ONE))
    private val draft = RecommendationDraft(uid, "TEST", Advice.BUY,
        InvestmentThesis(Stance.POSITIVE, "Рост", null, 60), idea.validUntil, listOf("F1"),
        "Причина", "Риск", "Условие", trade = terms)

    @Test
    fun `locally sized proposal shows only verified conditions and never exposes private identifiers`() {
        val text = input.copy(recommendations = listOf(draft)).tradeAssessment(model).single()
        text shouldContain "TEST"
        text shouldContain "2 из 4"
        text shouldContain "8,00 ₽"
        text shouldContain "2–4 ₽"
        text shouldContain "ниже 1 ₽"
        text shouldContain "60 дн."
        text shouldNotContain "891234"
        text shouldNotContain "private-uid"
        val mismatched = input.copy(recommendations = listOf(draft.copy(trade = terms.copy(accountRef = "A2"))))
        mismatched.tradeAssessment(model).single() shouldNotContain "8,00 ₽"
    }

    @Test
    fun `a block is explained and never mistaken for a preview or a recommendation`() {
        val refused = input.copy(recommendations = listOf(draft.copy(trade = null, blocks = setOf("VALUATION"))))
        val text = refused.tradeAssessment(model).single()
        text shouldContain "оценк"
        text shouldNotContain "VALUATION"
        text shouldNotContain "лотов"
        val onlyReview = input.copy(recommendations = listOf(draft.copy(trade = null, blocks = setOf("REVIEW_ACTION"))))
        onlyReview.tradeAssessment(model.copy(trades = emptyList())).single() shouldContain "без условий сделки"
    }

    @Test
    fun `a replacement never promotes two independent legs`() {
        val replacement = action.copy(action = ReviewAction.REPLACE, replacementInstrumentRef = "I2")
        val text = input.copy(recommendations = listOf(draft)).tradeAssessment(model.copy(review = listOf(replacement)))
            .joinToString()
        text shouldContain "Замена"
        text shouldNotContain "8,00 ₽"
    }
}
