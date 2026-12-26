package ru.enzolu.invest.analytics.evaluation

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class ShadowOrderBondTest {
    private val now = Instant.parse("2026-12-01T16:30:00Z")
    private val date = LocalDate.parse("2026-12-01")
    private val account = Account(7, "sandbox", AccountKind.SANDBOX_SHADOW, "Shadow", true)
    private val quote = BondQuoteBasis(InstrumentUid("bond"), "BOND", "TQOB", date, BigDecimal("100"),
        BigDecimal("1000"), BigDecimal("15"), BigDecimal("0.01"))
    private val terms = TradeTerms(4, 7, "A1", 2, 2, 3, BigDecimal("6100"), BigDecimal("6092.436"),
        BigDecimal("900"), BigDecimal("1015"), now, "RGBITR", BigDecimal("600"), Confidence.HIGH, false, true,
        bondQuote = quote)

    private fun plan(value: TradeTerms) = ShadowOrderPlanner.plan(Recommendation(RecommendationDraft(
        quote.uid, quote.code, Advice.BUY, InvestmentThesis(Stance.POSITIVE, "Рост", null, 30), date.plusDays(2),
        listOf("F1"), "Причина", "Риск", "Данные", trade = value), 42, 42, null, 1, date, now), account)

    private val requests = mutableListOf<SandboxOrderRequest>()
    private val inserted = mutableListOf<ShadowOrder>()
    private val orders = object : ShadowOrderRepository {
        override fun insertPlanned(order: ShadowOrder) = inserted.add(order)
        override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = true
        override fun find(from: LocalDate, through: LocalDate) = inserted
    }
    private val trading = object : SandboxTradingPort {
        override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt {
            requests += request
            return SandboxOrderReceipt("fake", 2, 2, "FILLED")
        }
    }
    private fun executor(at: Instant = now) =
        ShadowOrderExecutor(trading, true, orders, Clock.fixed(at, ZoneOffset.UTC))

    @Test
    fun `verified dirty reference stays in rubles while the exact clean points reach the adapter`() {
        val intent = (plan(terms) as ShadowOrderPlan.Accepted).intent
        executor().submit(account, intent)
        inserted.single().referencePrice.compareTo(BigDecimal("1015")) shouldBe 0
        requests.single().priceType shouldBe SandboxPriceType.POINT
        requests.single().limitPrice.compareTo(BigDecimal("100")) shouldBe 0
        requests.single().quantityLots shouldBe 2
        val smaller = terms.copy(bondQuote = quote.copy(nominalRub = BigDecimal("500"), cleanPoints = BigDecimal("200")))
        executor().submit(account, (plan(smaller) as ShadowOrderPlan.Accepted).intent)
        requests.last().limitPrice.compareTo(BigDecimal("200")) shouldBe 0
    }

    @Test
    fun `invalid quote precision binding or total cost fails before creating a retryable order`() {
        val invalid = listOf(quote.copy(date = date.minusDays(1)), quote.copy(board = "TQBR"),
            quote.copy(uid = InstrumentUid("other")), quote.copy(code = "OTHER"), quote.copy(tickPoints = null),
            quote.copy(tickPoints = BigDecimal("0.03")), quote.copy(accruedRub = BigDecimal.ZERO),
            quote.copy(cleanPoints = BigDecimal("100.0000000001"), tickPoints = BigDecimal("0.0000000001"),
                accruedRub = BigDecimal("14.999999999")))
        for (invalidQuote in invalid) {
            plan(terms.copy(bondQuote = invalidQuote)) shouldBe ShadowOrderPlan.Rejected("BOND_PRICE_UNVERIFIED")
        }
        plan(terms.copy(maxBudgetRub = BigDecimal("6090"))) shouldBe ShadowOrderPlan.Rejected("BOND_PRICE_UNVERIFIED")
        val intent = (plan(terms) as ShadowOrderPlan.Accepted).intent
        for (forged in listOf(intent.copy(limitPriceRub = BigDecimal("100")), intent.copy(quantityLots = 3),
            intent.copy(quantityUnits = BigDecimal.TEN), intent.copy(bond = false))) {
            shouldThrow<IllegalStateException> { executor().submit(account, forged) }
        }
        shouldThrow<IllegalStateException> { executor(now.plusSeconds(86400)).submit(account, intent) }
        shouldThrow<IllegalStateException> { executor().submit(account.copy(kind = AccountKind.REAL), intent) }
        inserted shouldBe emptyList()
        requests shouldBe emptyList()
    }
}
