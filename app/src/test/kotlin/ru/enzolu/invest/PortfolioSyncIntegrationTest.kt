package ru.enzolu.invest

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.schedule.DailySnapshotJob
import ru.enzolu.invest.storage.PostgresTestcontainer

/** Real Spring wiring and PostgreSQL, fake broker: the collect step end to end without T-Invest. */
@SpringBootTest(properties = ["invest.tinvest.token=test-token", "invest.telegram.enabled=false"])
@Import(PostgresTestcontainer::class, PortfolioSyncIntegrationTest.FakeBrokerConfig::class)
class PortfolioSyncIntegrationTest @Autowired constructor(
    private val job: DailySnapshotJob,
    private val sync: PortfolioSync,
    private val accounts: AccountRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val instruments: InstrumentRepository,
) {

    @TestConfiguration(proxyBeanMethods = false)
    class FakeBrokerConfig {
        @Bean
        @Primary
        fun fakeBroker(): BrokerPort = FakeBroker()
    }

    class FakeBroker : BrokerPort {
        override fun accounts() = listOf(BrokerAccount(BROKER_ACCOUNT, "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")))

        override fun portfolio(account: Account): PortfolioSnapshot {
            val now = Instant.now()
            return PortfolioSnapshot(
                accountId = account.id!!, tradingDate = now.moscowDate(), takenAt = now,
                totalValue = rub("100000"), cash = rub("10000"),
                positions = listOf(Position(SBER, BigDecimal("300"), rub("90000"), rub("300"), rub("280"), null, rub("6000"))),
            )
        }

        override fun operations(account: Account, from: Instant, to: Instant): List<Operation> = listOf(
            Operation(
                brokerOpId = "op-1", accountId = account.id!!, parentBrokerOpId = null, ts = OP_TS,
                type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
                instrumentUid = SBER, quantity = BigDecimal("300"), price = rub("280"), amount = rub("-84000"),
            ),
        ).filter { it.ts >= from && it.ts < to }

        override fun instrument(uid: InstrumentUid): Instrument? = if (uid != SBER) null else Instrument(
            uid = SBER, figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR", isin = "RU0009029540",
            type = InstrumentType.SHARE, name = "Сбербанк", sector = "financial", lot = 10, currency = CurrencyCode.RUB,
            nominal = null, flags = emptySet(), emitterId = null, updatedAt = Instant.now(),
        )
    }

    @Test
    fun `daily job stores account, snapshot, operations and instruments, and a second sync is idempotent`() {
        job.run()
        val second = sync.syncAll().single { it.account.brokerAccountId == BROKER_ACCOUNT }

        val accountId = accounts.findByBrokerAccountId(BROKER_ACCOUNT)!!.id!!
        snapshots.findLatest(accountId)!!.positions.map { it.instrumentUid } shouldContainExactly listOf(SBER)
        operations.findSince(accountId, Instant.EPOCH).map { it.brokerOpId } shouldContainExactly listOf("op-1")
        instruments.findByUid(SBER)!!.ticker shouldBe "SBER"
        second.consistency.ok shouldBe true
        sync.latestStored().single { it.account.brokerAccountId == BROKER_ACCOUNT }.instruments.keys shouldBe setOf(SBER)
    }

    private companion object {
        const val BROKER_ACCOUNT = "2000999001"
        val SBER = InstrumentUid("e6123145-9665-43e0-8413-cd61b8aa9b13")
        val OP_TS: Instant = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)

        fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    }
}
