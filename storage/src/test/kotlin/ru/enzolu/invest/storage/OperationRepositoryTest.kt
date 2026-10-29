package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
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
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.PROGRESS), fee(accountId)))

        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.findSince(accountId, Instant.parse("2026-10-28T00:00:00Z")) shouldContainExactly
            listOf(buy(accountId, OperationState.EXECUTED), fee(accountId))
    }

    @Test
    fun `quantity ten round-trips without negative scale`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        val operation = buy(accountId, OperationState.EXECUTED).copy(quantity = BigDecimal("10"))
        repository.saveAll(listOf(operation))

        repository.findSince(accountId, Instant.parse("2026-10-28T00:00:00Z")) shouldContainExactly listOf(operation)
    }

    @Test
    fun `findSince excludes older operations`() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Счёт", true, null)).id!!
        repository.saveAll(listOf(buy(accountId, OperationState.EXECUTED), fee(accountId)))

        repository.findSince(accountId, Instant.parse("2026-10-28T10:00:01Z")) shouldContainExactly listOf(fee(accountId))
    }
}
