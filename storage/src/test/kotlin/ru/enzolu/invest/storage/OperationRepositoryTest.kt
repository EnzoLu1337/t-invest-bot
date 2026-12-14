package ru.enzolu.invest.storage

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class OperationRepositoryTest @Autowired constructor(
    private val accounts: AccountRepository,
    private val repository: OperationRepository,
) {

    private fun buy(accountId: Long, state: OperationState) = Operation(
        brokerOpId = "op-1", accountId = accountId, parentBrokerOpId = null,
        ts = Instant.parse("2026-10-28T10:00:00Z"), type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY",
        state = state, instrumentUid = InstrumentUid("share-uid"), quantity = BigDecimal("5"),
        price = Money.of("293.4", CurrencyCode.RUB), amount = Money.of("-1467", CurrencyCode.RUB),
    )

    private fun fee(accountId: Long) = Operation(
        brokerOpId = "op-2", accountId = accountId, parentBrokerOpId = "op-1",
        ts = Instant.parse("2026-10-28T10:00:01Z"), type = OperationType.BROKER_FEE, rawType = "OPERATION_TYPE_BROKER_FEE",
        state = OperationState.EXECUTED, instrumentUid = InstrumentUid("share-uid"), quantity = null,
        price = null, amount = Money.of("-0.59", CurrencyCode.RUB),
    )

    @Test
    fun `saving the same operations twice is idempotent and updates state`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.PROGRESS), fee(accountId)))

        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.findSince(accountId, Instant.parse("2026-10-28T00:00:00Z")) shouldContainExactly
            listOf(buy(accountId, OperationState.EXECUTED), fee(accountId))
    }

    @Test
    fun `optional trade identifiers survive replacement and can be corrected together`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val original = buy(accountId, OperationState.EXECUTED)
        val enriched = original.copy(positionUid = "pos", assetUid = "asset", figi = "figi",
            instrumentKind = "INSTRUMENT_TYPE_SHARE")
        repository.replaceSince(accountId, original.ts, listOf(enriched))
        repository.findSince(accountId, original.ts) shouldContainExactly listOf(enriched)
        for (kind in listOf("INSTRUMENT_TYPE_OPTION", "INSTRUMENT_TYPE_FUTURES", "UNRECOGNIZED:999")) {
            val updated = enriched.copy(instrumentKind = kind)
            repository.saveAll(listOf(updated))
            repository.findSince(accountId, original.ts) shouldContainExactly listOf(updated)
        }
        val corrected = original.copy(instrumentUid = InstrumentUid("corrected"))
        repository.saveAll(listOf(corrected))
        repository.findSince(accountId, original.ts) shouldContainExactly listOf(corrected)
    }

    @Test
    fun `quantity ten round-trips without negative scale`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val operation = buy(accountId, OperationState.EXECUTED).copy(quantity = BigDecimal("10"))
        repository.saveAll(listOf(operation))

        repository.findSince(accountId, Instant.parse("2026-10-28T00:00:00Z")) shouldContainExactly listOf(operation)
    }

    @Test
    fun `findSince excludes older operations`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.findSince(accountId, Instant.parse("2026-10-28T10:00:01Z")) shouldContainExactly listOf(fee(accountId))
    }

    @Test
    fun `the same broker operation id is stored separately per account`() {
        val first = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val second = accounts.upsert(Account(null, "2000999999", AccountKind.SANDBOX_SHADOW, "Тень", true)).id!!

        repository.saveAll(listOf(buy(first, OperationState.EXECUTED), buy(second, OperationState.PROGRESS)))

        val from = Instant.parse("2026-10-28T00:00:00Z")
        repository.findSince(first, from) shouldContainExactly listOf(buy(first, OperationState.EXECUTED))
        repository.findSince(second, from) shouldContainExactly listOf(buy(second, OperationState.PROGRESS))
    }

    @Test
    fun `findSince orders operations with equal time by insertion`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val trade = buy(accountId, OperationState.EXECUTED)
        val sameTimeFee = fee(accountId).copy(ts = trade.ts)

        repository.saveAll(listOf(trade, sameTimeFee))

        repository.findSince(accountId, trade.ts) shouldContainExactly listOf(trade, sameTimeFee)
    }

    @Test
    fun `latestTs returns null when account has no operations`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!

        repository.latestTs(accountId) shouldBe null
    }

    @Test
    fun `latestTs returns newest operation timestamp`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.latestTs(accountId) shouldBe fee(accountId).ts
    }

    @Test
    fun `replaceSince replaces the window and keeps older operations`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!
        val old = buy(accountId, OperationState.EXECUTED).copy(brokerOpId = "op-old", ts = Instant.parse("2026-10-20T10:00:00Z"))
        repository.saveAll(listOf(old, buy(accountId, OperationState.PROGRESS)))
        val renamed = buy(accountId, OperationState.EXECUTED).copy(brokerOpId = "op-1-final")

        repository.replaceSince(accountId, Instant.parse("2026-10-25T00:00:00Z"), listOf(renamed, fee(accountId)))

        repository.findSince(accountId, Instant.EPOCH) shouldContainExactly listOf(old, renamed, fee(accountId))
    }

    @Test
    fun `replaceSince rejects operations before the window`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true)).id!!

        shouldThrow<org.springframework.dao.InvalidDataAccessApiUsageException> {
            repository.replaceSince(accountId, Instant.parse("2026-10-29T00:00:00Z"), listOf(buy(accountId, OperationState.EXECUTED)))
        }
    }
}
