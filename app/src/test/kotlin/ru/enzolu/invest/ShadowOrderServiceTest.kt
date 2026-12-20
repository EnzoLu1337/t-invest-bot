package ru.enzolu.invest

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.evaluation.ShadowOrderExecutor
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.PriceLevels
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.digest.TradeTerms
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.SandboxAccountReader
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.config.ShadowOrderService

class ShadowOrderServiceTest {
    private val account = Account(7, "sandbox", AccountKind.SANDBOX_SHADOW, "Shadow", true)
    private val recommendation = Recommendation(
        RecommendationDraft(
            InstrumentUid("share-1"), "SBER", Advice.BUY,
            InvestmentThesis(Stance.POSITIVE, "Рост", null, 30), LocalDate.parse("2027-01-01"), listOf("F1"),
            "Причина", "Риск", "Неопределённость", trade = TradeTerms(
                4, 7, "sandbox", 1, 1, 1, BigDecimal("2000"), BigDecimal("100"), BigDecimal("8000"),
                BigDecimal("100"), Instant.parse("2026-12-01T16:30:00Z"), "MCFTR", BigDecimal("200"),
                Confidence.HIGH, false, false, levels = PriceLevels(BigDecimal("95"), BigDecimal("105"), null, null),
            ),
        ),
        42, 42, null, 1, LocalDate.parse("2026-12-08"), triggeredAt = Instant.parse("2026-12-02T16:00:00Z"),
    )

    @Test
    fun `submit command plans and executes one sandbox recommendation`() {
        val repository = FakeShadowOrders()
        val service = service(repository)

        service.run("submit SBER") shouldContain "Sandbox-заявка отправлена"
        repository.inserted.single().idempotencyKey shouldContain "shadow:42"
    }

    @Test
    fun `automatic execution submits only a recommendation delivered today`() {
        val repository = FakeShadowOrders()
        val service = service(repository, recommendation.copy(
            deliveredAt = Instant.parse("2026-12-20T09:00:00Z"),
            draft = recommendation.draft.copy(trade = recommendation.draft.trade!!.copy(accountId = 42)),
        ))

        service.automatic().submitted shouldBe 1
        repository.inserted.single().idempotencyKey shouldContain "shadow:42"
    }

    @Test
    fun `automatic execution skips an older recommendation`() {
        val repository = FakeShadowOrders()
        val service = service(repository, recommendation.copy(deliveredAt = Instant.parse("2026-12-19T09:00:00Z")))

        service.automatic().submitted shouldBe 0
        repository.inserted shouldBe emptyList()
    }

    @Test
    fun `status command exposes counts without account identifiers`() {
        val service = service(FakeShadowOrders())

        service.run("status") shouldContain "planned=0"
        service.run("status") shouldContain "Shadow"
    }

    @Test
    fun `import command stores accessible sandbox accounts without exposing identifiers`() {
        val saved = mutableListOf<Account>()
        val service = service(FakeShadowOrders(), accountReader = object : SandboxAccountReader {
            override fun accounts() = listOf(BrokerAccount("sandbox-live", "Sandbox", null))
        }, savedAccounts = saved)

        service.run("import") shouldBe "Импортировано sandbox-счетов: 1."
        saved.last().kind shouldBe AccountKind.SANDBOX_SHADOW
        saved.last().name shouldBe "Sandbox"
    }

    @Test
    fun `submit command stops when recommendation account differs`() {
        val repository = FakeShadowOrders()
        val mismatched = recommendation.copy(draft = recommendation.draft.copy(
            trade = recommendation.draft.trade!!.copy(accountId = 99),
        ))
        val service = service(repository, mismatched)

        service.run("submit SBER") shouldContain "другому счёту"
        repository.inserted shouldBe emptyList()
    }

    private fun service(
        repository: FakeShadowOrders,
        current: Recommendation = recommendation,
        accountReader: SandboxAccountReader = SandboxAccountReader { emptyList() },
        savedAccounts: MutableList<Account> = mutableListOf(),
    ): ShadowOrderService {
        val trading = object : SandboxTradingPort {
            override fun submit(request: SandboxOrderRequest) = SandboxOrderReceipt("order-1", 1, 0, "NEW")
        }
        val executor = ShadowOrderExecutor(trading, enabled = true, orders = repository,
            clock = Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC))
        return ShadowOrderService(
            object : AccountRepository {
                override fun upsert(account: Account) = account.also(savedAccounts::add)
                override fun findByBrokerAccountId(brokerAccountId: String) = account
                override fun findAllActive() = listOf(account)
            },
            object : RecommendationHistory {
                override fun unsettled(through: LocalDate) = listOf(current)
                override fun latest(uids: Set<InstrumentUid>, through: LocalDate) = listOf(current)
            },
            repository,
            executor,
            Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC),
            accountReader,
        )
    }

    private class FakeShadowOrders : ShadowOrderRepository {
        val inserted = mutableListOf<ShadowOrder>()
        override fun insertPlanned(order: ShadowOrder): Boolean {
            inserted += order
            return true
        }
        override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = true
        override fun find(from: LocalDate, through: LocalDate): List<ShadowOrder> = inserted
    }
}
