package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import jakarta.persistence.EntityManager
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.storage.snapshot.deploymentStart

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class PortfolioSnapshotRepositoryTest @Autowired constructor(
    private val accounts: AccountRepository,
    private val repository: PortfolioSnapshotRepository,
    private val entityManager: EntityManager,
    private val jdbc: JdbcClient,
) {

    @Test
    fun `real migration cutoffs are near test database creation and independent of read timezone`() {
        val flags = repository.snapshotFlags()
        val now = Instant.now()
        listOf(flags.presence, flags.operations).forEach { (it in now.minusSeconds(86400)..now) shouldBe true }
        jdbc.sql("set local time zone 'Pacific/Auckland'").update()
        repository.snapshotFlags() shouldBe flags
    }

    @Test
    fun `deployment suffix resolves across rollover but rejects missing or unrelated evidence`() {
        val instant = Instant.ofEpochMilli(1800000000001L)
        val wallTime = LocalDateTime.ofInstant(instant.minusSeconds(14400), ZoneOffset.UTC)
        deploymentStart(wallTime, "0000000001") shouldBe instant
        deploymentStart(wallTime, null) shouldBe null
        deploymentStart(wallTime, "1") shouldBe null
        deploymentStart(wallTime, "1234567890") shouldBe null
    }

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun snapshot(accountId: Long, date: String, total: String) = PortfolioSnapshot(
        accountId = accountId,
        tradingDate = LocalDate.parse(date),
        takenAt = Instant.parse("${date}T16:15:00Z"),
        totalValue = rub(total),
        cash = rub("42351.31"),
        positions = listOf(
            Position(
                instrumentUid = InstrumentUid("share-uid"),
                quantity = BigDecimal("45"),
                marketValue = rub("13203"),
                currentPrice = rub("293.4"),
                averagePrice = rub("280.12"),
                accruedInterest = null,
                expectedYield = rub("597.6"),
            ),
        ),
    )

    @Test
    fun `saves and reads the latest snapshot with positions`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        repository.save(snapshot(accountId, "2026-10-27", "150000"))
        val latest = snapshot(accountId, "2026-10-28", "155145.89")
        repository.save(latest)

        repository.findLatest(accountId) shouldBe latest
    }

    @Test
    fun `legacy snapshots do not assert presence until a new snapshot replaces them`() {
        val accountId = accounts.upsert(Account(null, "legacy-snapshot", AccountKind.REAL, "Счёт", true)).id!!
        entityManager.flush()
        jdbc.sql(
            """
            insert into portfolio_snapshot
                (account_id, trading_date, taken_at, total_value, total_value_currency, cash, cash_currency, positions)
            values (:id, date '2026-10-28', timestamptz '2026-10-28 16:15:00Z', 100, 'RUB', 0, 'RUB', '[]')
            """.trimIndent(),
        ).param("id", accountId).update()
        entityManager.clear()

        val legacy = repository.findLatest(accountId)!!
        legacy.totalValue shouldBe rub("100")
        legacy.cash shouldBe rub("0")
        legacy.observedTotalValue shouldBe null
        legacy.observedCash shouldBe null
        legacy.operationsSynced shouldBe false

        repository.save(legacy.copy(totalValueObserved = true, operationsSynced = true))
        entityManager.flush()
        entityManager.clear()
        val onlyTotal = repository.findLatest(accountId)!!
        onlyTotal.observedTotalValue shouldBe rub("100")
        onlyTotal.observedCash shouldBe null
        onlyTotal.operationsSynced shouldBe true

        repository.save(onlyTotal.copy(totalValue = rub("0"), totalValueObserved = false, cashObserved = true))
        entityManager.flush()
        entityManager.clear()
        val onlyCash = repository.findLatest(accountId)!!
        onlyCash.observedTotalValue shouldBe null
        onlyCash.observedCash shouldBe rub("0")
    }

    @Test
    fun `saving twice for the same date replaces the snapshot`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        repository.save(snapshot(accountId, "2026-10-28", "150000"))
        val replacement = snapshot(accountId, "2026-10-28", "155145.89")

        repository.save(replacement)

        repository.findRange(accountId, LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31")) shouldContainExactly
            listOf(replacement)
    }
}
