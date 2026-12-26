package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.sql.Types
import jakarta.persistence.EntityManager
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class ShadowOrderRepositoryTest @Autowired constructor(
    private val accounts: AccountRepository,
    private val repository: ShadowOrderRepository,
    private val jdbc: JdbcClient,
    private val entityManager: EntityManager,
) {
    @Test
    fun `idempotency and receipt reconciliation persist without overwriting duplicate`() {
        val account = accounts.upsert(Account(null, "sandbox-1", AccountKind.SANDBOX_SHADOW, "Shadow", true))
        entityManager.flush()
        val runId = jdbc.sql("""
            insert into digest_run (run_date, kind, role, status, started_at, destination)
            values (:date, 'MANUAL', 'OFFICIAL', 'RUNNING', :started, :destination)
            returning id
        """.trimIndent())
            .param("date", LocalDate.parse("2026-12-01"))
            .param("started", Instant.parse("2026-12-01T16:00:00Z").atOffset(ZoneOffset.UTC), Types.TIMESTAMP_WITH_TIMEZONE)
            .param("destination", "0".repeat(64))
            .query(Long::class.java).single()
        val order = ShadowOrder("shadow:42:share-1:7", runId, LocalDate.parse("2026-12-01"), account.id!!,
            InstrumentUid("share-1"), TradeSide.BUY, 2, BigDecimal("20"), BigDecimal("105"), BigDecimal("100"),
            Instant.parse("2026-12-01T16:30:00Z"), bond = true, submittedLimit = BigDecimal("10.5"),
            submittedPriceType = SandboxPriceType.POINT)

        repository.insertPlanned(order) shouldBe true
        repository.insertPlanned(order.copy(limitPrice = BigDecimal("999"))) shouldBe false

        val receipt = SandboxOrderReceipt("broker-1", 2, 1, "PARTIAL", BigDecimal("102"),
            Instant.parse("2026-12-02T10:00:00Z"), "pt.")
        repository.recordReceipt(order.idempotencyKey, receipt, ShadowOrderStatus.PARTIAL) shouldBe true
        repository.find(LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-01")) shouldBe listOf(
            order.copy(status = ShadowOrderStatus.PARTIAL, brokerOrderId = "broker-1", executedLots = 1,
                executedPrice = BigDecimal("102"), receivedAt = receipt.receivedAt, executedCurrency = "pt."),
        )
        repository.recordReceipt(order.idempotencyKey, receipt, ShadowOrderStatus.PARTIAL) shouldBe false

        // 058 defaulted all existing intents to false, including bonds. Never infer a native limit.
        val legacy = order.copy(idempotencyKey = "legacy", instrumentUid = InstrumentUid("masked"),
            bond = false, submittedLimit = null, submittedPriceType = null)
        repository.insertPlanned(legacy) shouldBe true
        jdbc.sql("""
            insert into digest_recommendation(run_id, instrument_uid, code, action, stance, business_view,
                horizon_days, valid_until, evidence, reason, counter_argument, uncertainty, blocks, trade_terms)
            values (:run, 'masked', 'BOND', 'BUY', 'POSITIVE', 'test', 30, :day,
                    '["F1"]', 'test', 'test', 'test', '[]', '{"bond":true}')
        """.trimIndent()).param("run", runId).param("day", order.issuedDate).update() shouldBe 1
        repository.find(order.issuedDate, order.issuedDate).single { it.idempotencyKey == "legacy" } shouldBe
            legacy.copy(bond = true)
        repository.recordReceipt("legacy", receipt, ShadowOrderStatus.PARTIAL) shouldBe true
        val recorded = repository.find(order.issuedDate, order.issuedDate).single { it.idempotencyKey == "legacy" }
        recorded.executedCurrency shouldBe "pt."
        recorded.executedLots shouldBe 1
        recorded.submittedLimit shouldBe null
    }
}
