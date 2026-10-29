package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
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

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class PortfolioSnapshotRepositoryTest @Autowired constructor(
    private val accounts: AccountRepository,
    private val repository: PortfolioSnapshotRepository,
) {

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
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.save(snapshot(accountId, "2026-10-27", "150000"))
        val latest = snapshot(accountId, "2026-10-28", "155145.89")
        repository.save(latest)

        repository.findLatest(accountId) shouldBe latest
    }

    @Test
    fun `saving twice for the same date replaces the snapshot`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.save(snapshot(accountId, "2026-10-28", "150000"))
        val replacement = snapshot(accountId, "2026-10-28", "155145.89")

        repository.save(replacement)

        repository.findRange(accountId, LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31")) shouldContainExactly
            listOf(replacement)
    }
}
