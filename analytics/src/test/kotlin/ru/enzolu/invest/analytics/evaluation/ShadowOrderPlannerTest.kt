package ru.enzolu.invest.analytics.evaluation

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.PriceLevels
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.digest.TradeTerms
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class ShadowOrderPlannerTest {
    private val uid = InstrumentUid("share-1")
    private val account = Account(7, "sandbox", AccountKind.SANDBOX_SHADOW, "Shadow", true)
    private val terms = TradeTerms(4, 7, "sandbox", 2, 2, 10, BigDecimal("2000"), BigDecimal("2000"),
        BigDecimal("8000"), BigDecimal("100"), Instant.parse("2026-12-01T16:30:00Z"), "MCFTR", BigDecimal("200"),
        Confidence.HIGH, false, false, levels = PriceLevels(BigDecimal("95"), BigDecimal("105"), null, null))
    private fun recommendation(action: Advice = Advice.BUY, triggeredAt: Instant? = Instant.parse("2026-12-02T16:00:00Z"), blocks: Set<String> = emptySet()) =
        Recommendation(RecommendationDraft(uid, "SBER", action,
            InvestmentThesis(Stance.POSITIVE, "Рост", null, 30), LocalDate.parse("2027-01-01"), listOf("F1"),
            "Причина", "Риск", "Неопределённость", blocks, terms), 42, 42, null, 1,
            LocalDate.parse("2026-12-08"), triggeredAt = triggeredAt)

    @Test
    fun `accepted intent is stable and uses safe limit and full units`() {
        val result = ShadowOrderPlanner.plan(recommendation(), account)

        result shouldBe ShadowOrderPlan.Accepted(ShadowOrderIntent("shadow:42:share-1:7", 42, 7, uid,
            ru.enzolu.invest.domain.policy.TradeSide.BUY, 2, BigDecimal("20"), BigDecimal("105"), false,
            BigDecimal("100"), LocalDate.parse("2026-12-01")))
    }

    @Test
    fun `legacy bond reference in rubles is never a point limit`() {
        val draft = recommendation().draft.copy(trade = terms.copy(bond = true, levels = null, benchmark = "RGBITR"))
        ShadowOrderPlanner.plan(recommendation().copy(draft = draft), account) shouldBe
            ShadowOrderPlan.Rejected("BOND_PRICE_UNVERIFIED")
    }

    @Test
    fun `real account is rejected before planning`() {
        ShadowOrderPlanner.plan(recommendation(), account.copy(kind = AccountKind.REAL)) shouldBe
            ShadowOrderPlan.Rejected("ACCOUNT_KIND")
    }

    @Test
    fun `conditional recommendation requires confirmed trigger and duplicate key is rejected`() {
        ShadowOrderPlanner.plan(recommendation(triggeredAt = null), account) shouldBe
            ShadowOrderPlan.Rejected("TRIGGER_NOT_REACHED")
        ShadowOrderPlanner.plan(recommendation(), account, setOf("shadow:42:share-1:7")) shouldBe
            ShadowOrderPlan.Rejected("DUPLICATE")
    }
}
