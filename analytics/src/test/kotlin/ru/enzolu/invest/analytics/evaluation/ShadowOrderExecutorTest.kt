package ru.enzolu.invest.analytics.evaluation

import io.kotest.assertions.throwables.shouldThrow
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
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class ShadowOrderExecutorTest {
    private val account = Account(7, "sandbox", AccountKind.SANDBOX_SHADOW, "Shadow", true)
    private val recommendation = Recommendation(
        RecommendationDraft(InstrumentUid("share-1"), "SBER", Advice.BUY,
            InvestmentThesis(Stance.POSITIVE, "Рост", null, 30), LocalDate.parse("2027-01-01"), listOf("F1"),
            "Причина", "Риск", "Неопределённость", trade = TradeTerms(4, 7, "sandbox", 2, 2, 10,
                BigDecimal("2000"), BigDecimal("2000"), BigDecimal("8000"), BigDecimal("100"),
                Instant.parse("2026-12-01T16:30:00Z"), "MCFTR", BigDecimal("200"), Confidence.HIGH, false, false,
                levels = PriceLevels(BigDecimal("95"), BigDecimal("105"), null, null))),
        42, 42, null, 1, LocalDate.parse("2026-12-08"), triggeredAt = Instant.parse("2026-12-02T16:00:00Z"),
    )

    @Test
    fun `disabled executor never reaches trading port`() {
        var calls = 0
        val port = object : SandboxTradingPort {
            override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt {
                calls++
                error("must not be called")
            }
        }
        val intent = (ShadowOrderPlanner.plan(recommendation, account) as ShadowOrderPlan.Accepted).intent

        shouldThrow<IllegalStateException> { ShadowOrderExecutor(port).submit(account, intent) }
        calls shouldBe 0
    }

    @Test
    fun `enabled executor maps intent and verifies receipt`() {
        var seen: SandboxOrderRequest? = null
        var saved: ShadowOrder? = null
        var savedStatus: ShadowOrderStatus? = null
        val repository = object : ShadowOrderRepository {
            override fun insertPlanned(order: ShadowOrder): Boolean { saved = order; return true }
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus): Boolean {
                savedStatus = status
                return true
            }
            override fun find(from: LocalDate, through: LocalDate): List<ShadowOrder> = emptyList()
        }
        val port = object : SandboxTradingPort {
            override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt {
                seen = request
                return SandboxOrderReceipt("order-1", 2, 2, "EXECUTED")
            }
        }
        val intent = (ShadowOrderPlanner.plan(recommendation, account) as ShadowOrderPlan.Accepted).intent

        ShadowOrderExecutor(port, enabled = true, orders = repository).submit(account, intent).orderId shouldBe "order-1"
        val request = requireNotNull(seen)
        request.quantityLots shouldBe 2
        request.priceType.name shouldBe "CURRENCY"
        request.idempotencyKey shouldBe "shadow:42:share-1:7"
        saved!!.idempotencyKey shouldBe "shadow:42:share-1:7"
        savedStatus shouldBe ShadowOrderStatus.FILLED
    }

    @Test
    fun `direct unverified bond intent is blocked before persistence or broker call`() {
        var seen: SandboxOrderRequest? = null
        var saved: ShadowOrder? = null
        val repository = object : ShadowOrderRepository {
            override fun insertPlanned(order: ShadowOrder): Boolean { saved = order; return true }
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = true
            override fun find(from: LocalDate, through: LocalDate): List<ShadowOrder> = emptyList()
        }
        val port = object : SandboxTradingPort {
            override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt {
                seen = request
                return SandboxOrderReceipt("bond-order", 2, 2, "EXECUTED")
            }
        }
        val intent = (ShadowOrderPlanner.plan(recommendation, account) as ShadowOrderPlan.Accepted)
            .intent.copy(bond = true)

        shouldThrow<IllegalStateException> {
            ShadowOrderExecutor(port, enabled = true, orders = repository).submit(account, intent)
        }.message shouldBe "BOND_PRICE_UNVERIFIED"
        seen shouldBe null
        saved shouldBe null
    }

    @Test
    fun `reconcile resolves planned order by its idempotency order id`() {
        val intent = (ShadowOrderPlanner.plan(recommendation, account) as ShadowOrderPlan.Accepted).intent
        val planned = ShadowOrder(
            intent.idempotencyKey, intent.recommendationRunId, intent.issuedDate, intent.accountId,
            intent.instrumentUid, intent.side, intent.quantityLots, intent.quantityUnits,
            intent.limitPriceRub, intent.referencePriceRub, Instant.parse("2026-12-02T10:00:00Z"),
        )
        var stateOrderId: String? = null
        var reconciled: ShadowOrderStatus? = null
        val repository = object : ShadowOrderRepository {
            override fun insertPlanned(order: ShadowOrder) = false
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus): Boolean {
                reconciled = status
                return true
            }
            override fun find(from: LocalDate, through: LocalDate) = listOf(planned)
        }
        val port = object : SandboxTradingPort {
            override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt = error("submit is not used")
            override fun state(account: Account, orderId: String): SandboxOrderReceipt {
                stateOrderId = orderId
                return SandboxOrderReceipt(orderId, 2, 2, "EXECUTION_REPORT_STATUS_FILL", BigDecimal("101"), Instant.EPOCH)
            }
        }

        ShadowOrderExecutor(port, enabled = true, orders = repository)
            .reconcile(account, LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-03")) shouldBe 1
        stateOrderId shouldBe intent.idempotencyKey
        reconciled shouldBe ShadowOrderStatus.FILLED
    }
}
