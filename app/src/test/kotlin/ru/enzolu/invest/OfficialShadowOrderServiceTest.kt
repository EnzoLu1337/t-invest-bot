package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.sql.DriverManager
import javax.sql.DataSource
import org.junit.jupiter.api.Test
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import ru.enzolu.invest.storage.digest.JdbcDigestRunStore
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import ru.enzolu.invest.analytics.evaluation.ShadowOrderExecutor
import ru.enzolu.invest.config.ShadowOrderService
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(properties = [
    "invest.tinvest.token=test-token", "invest.tinvest.target=127.0.0.1:9",
    "invest.telegram.enabled=false", "invest.market.sync-on-startup=false",
    "invest.schedule.collection-cron=-", "invest.digest.automatic-enabled=false",
    "invest.digest.omniroute.enabled=false", "invest.corporate-events.enabled=false",
])
@Import(PostgresTestcontainer::class)
class OfficialShadowOrderServiceTest @Autowired constructor(
    dataSource: DataSource,
    details: JdbcConnectionDetails,
    private val history: RecommendationHistory,
) {
    private val store = JdbcDigestRunStore(dataSource) {
        DriverManager.getConnection(details.jdbcUrl, details.username, details.password)
    }
    private val now = Instant.parse("2097-11-03T11:00:00Z")
    private val today = now.atZone(MOSCOW).toLocalDate()
    private val clock = Clock.fixed(now, MOSCOW)
    private val account = Account(7, "fake", AccountKind.SANDBOX_SHADOW, "Shadow", true)
    private val submitted = mutableListOf<SandboxOrderRequest>()
    private val inserted = mutableListOf<ShadowOrder>()
    private val repository = object : ShadowOrderRepository {
        override fun insertPlanned(order: ShadowOrder) = inserted.add(order)
        override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt, status: ShadowOrderStatus) = true
        override fun find(from: LocalDate, through: LocalDate) = inserted
    }
    private val trading = object : SandboxTradingPort {
        override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt {
            submitted += request
            return SandboxOrderReceipt("fake", 1, 1, "FILLED")
        }
        override fun state(account: Account, orderId: String) = SandboxOrderReceipt("fake", 1, 1, "FILLED")
    }
    private val service = ShadowOrderService(object : AccountRepository {
        override fun upsert(account: Account) = account
        override fun findByBrokerAccountId(brokerAccountId: String) = account
        override fun findAllActive() = listOf(account)
    }, history, repository, ShadowOrderExecutor(trading, true, repository, clock), clock,
        SandboxAccountReader { emptyList() })

    private fun trade(code: String, conditional: Boolean = false) =
        RecommendationDraft(InstrumentUid("synthetic-$code"), code, Advice.BUY,
            InvestmentThesis(Stance.POSITIVE, "Test business", null, 30), today.plusDays(2), listOf("F1"),
            "Test rationale", "Test counter", "Test uncertainty",
            trade = TradeTerms(4, 1, "A1", 1, 1, 1, BigDecimal("2000"), BigDecimal("1000"), BigDecimal("5000"),
                BigDecimal("1000"), now, "MCFTR", BigDecimal("500"), Confidence.HIGH, false, false,
                levels = if (conditional) PriceLevels(BigDecimal("999"), BigDecimal("1000")) else null))

    private fun issue(day: LocalDate, role: DigestRole, rows: List<RecommendationDraft>,
        reviews: List<TradeReview> = emptyList(), closes: List<TradeClose> = emptyList(),
        triggers: List<TradeTrigger> = emptyList(), partial: Boolean = false, unknown: Boolean = false,
    ) = requireNotNull(store.tryWithDate(day) { locked ->
        val kind = if (role == DigestRole.REVIEW) DigestRunKind.REVIEW else DigestRunKind.MANUAL
        val run = locked.start(kind, role, now, "a".repeat(64))
        val fact = Fact("F1", FactMetric.TOTAL, FactValue.Decimal(run.id.toBigDecimal(), FactUnit.MONEY, CurrencyCode.RUB),
            FactSource.TINVEST, day, observedAt = now)
        val archive = DigestArchive(FactSheet(day, now, emptyList(), emptyList(), listOf(fact),
            emptySet(), emptyList(), PolicyStatus.DRAFT, true), DIGEST_PROMPT_VERSION,
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Test [F1]", listOf("F1"))),
                emptyList(), emptyList())), recommendations = rows, tradeReviews = reviews,
            tradeCloses = closes, tradeTriggers = triggers)
        locked.rendered(run.id, archive, if (partial || unknown) listOf("one", "two") else listOf("one"))
        locked.beginPart(run.id, 1, now)
        locked.confirmPart(run.id, 1, 1, now)
        if (unknown) {
            locked.beginPart(run.id, 2, now)
            locked.unknownPart(run.id, 2, now)
        }
        run.id
    })

    @Test
    fun `only delivered official trades authorize sandbox even when later reviews change the same instruments`() {
        val early = trade("EARLY")
        val late = trade("LATE")
        val cancel = trade("CANCEL")
        val close = trade("CLOSE")
        val conditional = trade("TRIGGER", conditional = true)
        val day = today.minusDays(1)
        issue(day, DigestRole.REVIEW, listOf(early, trade("REVIEW")))
        issue(day, DigestRole.PREVIEW, listOf(trade("PREVIEW")))
        issue(day.minusDays(1), DigestRole.OFFICIAL, listOf(trade("PARTIAL")), partial = true)
        issue(day.minusDays(2), DigestRole.OFFICIAL, listOf(trade("UNKNOWN")), unknown = true)
        service.automatic().submitted shouldBe 0
        val official = issue(day, DigestRole.OFFICIAL, listOf(early, late, cancel, close, conditional))
        issue(day, DigestRole.REVIEW, listOf(late))
        issue(today, DigestRole.REVIEW, emptyList(),
            reviews = listOf(TradeReview(official, cancel.uid, ReviewKind.CANCELLED, "Test", listOf("F1"))),
            closes = listOf(TradeClose(official, close.uid, now.plusSeconds(1), BigDecimal.ONE, BigDecimal.TEN)),
            triggers = listOf(TradeTrigger(official, conditional.uid, now.plusSeconds(1))))
        history.issuedDetailed(day, today).count { it.draft.uid == late.uid } shouldBe 2
        history.officialUnsettled(today).single { it.draft.uid == conditional.uid }.triggeredAt shouldBe null
        history.officialLatest(setOf(close.uid), today).single().createdRunId shouldBe official
        history.officialExecutedBuys(setOf(close.uid), today) shouldBe emptyList()
        history.executedBuys(setOf(close.uid), today).size shouldBe 1
        service.automatic().submitted shouldBe 4
        inserted.map { it.recommendationRunId }.distinct() shouldBe listOf(official)
        submitted.map { it.instrumentUid }.toSet() shouldBe setOf(early.uid, late.uid, cancel.uid, close.uid)
        val second = service.automatic()
        second.submitted shouldBe 0
        second.reconciled shouldBe 4
        submitted.size shouldBe 4
    }
}
