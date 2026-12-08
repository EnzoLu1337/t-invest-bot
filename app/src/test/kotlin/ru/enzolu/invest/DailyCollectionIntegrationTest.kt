package ru.enzolu.invest

import java.nio.file.Path
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import ru.enzolu.invest.domain.port.LastPrice
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.mock.env.MockEnvironment
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor
import org.springframework.scheduling.config.CronTask
import org.springframework.scheduling.config.ScheduledTaskHolder
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.schedule.DailyCollectionJob
import ru.enzolu.invest.storage.PostgresTestcontainer

/** Real Spring wiring and PostgreSQL, fake T-Invest, MOEX and CBR: the daily collection end to end. */
@SpringBootTest(
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.enabled=false",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
    ],
)
@Import(PostgresTestcontainer::class, DailyCollectionIntegrationTest.FakeSourcesConfig::class)
class DailyCollectionIntegrationTest @Autowired constructor(
    private val job: DailyCollectionJob,
    private val sync: PortfolioSync,
    private val analysis: PortfolioAnalysis,
    private val accounts: AccountRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val instruments: InstrumentRepository,
    private val bars: MarketBarRepository,
    private val keyRates: KeyRateRepository,
    private val taskHolders: List<ScheduledTaskHolder>,
) {

    @TestConfiguration(proxyBeanMethods = false)
    class FakeSourcesConfig {
        @Bean
        @Primary
        fun fakeBroker(): BrokerPort = BROKER

        @Bean
        @Primary
        fun fakeMoex(): MoexPort = MOEX

        @Bean
        @Primary
        fun fakeCbr(): CbrPort = FakeCbr()
    }

    /** [failure], when set, fails [accounts], the first call of a sync; [portfolioCalls] counts snapshots. */
    class FakeBroker : BrokerPort {
        @Volatile var failure: RuntimeException? = null
        val portfolioCalls = AtomicInteger()

        override fun accounts(): List<BrokerAccount> {
            failure?.let { throw it }
            return listOf(BrokerAccount(BROKER_ACCOUNT, "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")))
        }

        override fun portfolio(account: Account): PortfolioSnapshot {
            portfolioCalls.incrementAndGet()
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

        override fun findInstrument(ticker: String): Instrument? = null
        override fun lastPrice(uid: InstrumentUid): LastPrice? = null

        override fun instrument(uid: InstrumentUid): Instrument? = if (uid != SBER) null else Instrument(
            uid = SBER, figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR", isin = "RU0009029540",
            type = InstrumentType.SHARE, name = "Сбербанк", sector = "financial", lot = 10, currency = CurrencyCode.RUB,
            nominal = null, flags = emptySet(), emitterId = null, updatedAt = Instant.now(),
        )
    }

    /** One bar per series dated `till`; [failure], when set, is thrown by every history call; [historyCalls] counts calls. */
    class FakeMoex : MoexPort {
        @Volatile var failure: RuntimeException? = null
        val historyCalls = AtomicInteger()

        override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
            historyCalls.incrementAndGet()
            failure?.let { throw it }
            return listOf(DailyBar(secid, board, till, BigDecimal("100"), market.unit, null))
        }

        override fun gCurve(date: LocalDate): List<GCurvePoint> = emptyList()

        override fun bondSchedule(secid: String): BondSchedule = throw MarketDataException("no bonds in this test")

        override fun securityInfo(secid: String) =
            SecurityInfo(secid, null, null, null, false, false, Instant.now().truncatedTo(ChronoUnit.SECONDS))
    }

    class FakeCbr : CbrPort {
        override fun fxRates(date: LocalDate): List<OfficialFx> = emptyList()

        override fun keyRates(from: LocalDate, till: LocalDate) = listOf(KeyRate(KEY_RATE_DATE, BigDecimal("16.5")))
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

    @Test
    fun `daily job stores market data for indices and held instruments, and the analysis reads it`() {
        job.run()
        val today = Instant.now().moscowDate()

        bars.latestDate("IMOEX", "SNDX") shouldBe today
        bars.latestDate("MCFTR", "RTSI") shouldBe today
        bars.latestDate("SBER", "TQBR") shouldBe today
        keyRates.latestDate() shouldBe KEY_RATE_DATE

        val account = sync.latestStored().single { it.account.brokerAccountId == BROKER_ACCOUNT }
        val position = analysis.analyze(account).positions.single()
        position.stats shouldNotBe null
        position.stats!!.lastClose shouldBe BigDecimal("100")
    }

    @Test
    fun `a market data failure does not stop the portfolio collection`() {
        val portfolioCalls = BROKER.portfolioCalls.get()
        val historyCalls = MOEX.historyCalls.get()
        MOEX.failure = IllegalStateException("unexpected ISS answer")
        try {
            job.run()
        } finally {
            MOEX.failure = null
        }

        MOEX.historyCalls.get() shouldBeGreaterThan historyCalls
        BROKER.portfolioCalls.get() shouldBe portfolioCalls + 1
        val accountId = accounts.findByBrokerAccountId(BROKER_ACCOUNT)!!.id!!
        snapshots.findLatest(accountId)!!.tradingDate shouldBe Instant.now().moscowDate()
    }

    @Test
    fun `a portfolio failure does not stop the market data collection`() {
        listOf(
            BrokerException("T-Invest is unavailable"),
            IllegalStateException("unexpected portfolio failure"),
        ).forEach { failure ->
            withClue(failure.toString()) {
                val portfolioCalls = BROKER.portfolioCalls.get()
                val historyCalls = MOEX.historyCalls.get()
                BROKER.failure = failure
                try {
                    job.run()
                } finally {
                    BROKER.failure = null
                }

                BROKER.portfolioCalls.get() shouldBe portfolioCalls
                MOEX.historyCalls.get() shouldBeGreaterThan historyCalls
            }
        }
    }

    @Test
    fun `the collection schedule is off in tests and defaults to weekday evenings`() {
        // This context sets the cron to "-": the job has no scheduled task.
        taskHolders.flatMap { it.scheduledTasks }.map { it.toString() } shouldNotContain JOB_RUN

        // Without the property, the same bean gets the production schedule (registered, never started here).
        val defaults = ScheduledAnnotationBeanPostProcessor().apply {
            setEmbeddedValueResolver { MockEnvironment().resolvePlaceholders(it) }
        }
        defaults.postProcessAfterInitialization(job, "dailyCollectionJob")
        val task = defaults.scheduledTasks.single()
        task.toString() shouldBe JOB_RUN
        (task.task as CronTask).expression shouldBe "0 5 19 * * MON-FRI"
    }

    private companion object {
        @JvmStatic
        @DynamicPropertySource
        fun policyFiles(registry: DynamicPropertyRegistry) {
            val loader = Thread.currentThread().contextClassLoader
            registry.add("invest.policy.path") {
                Path.of(requireNotNull(loader.getResource("policy.yaml")).toURI()).toString()
            }
            registry.add("invest.policy.overrides-path") {
                Path.of(requireNotNull(loader.getResource("instrument-overrides.yaml")).toURI()).toString()
            }
        }

        const val BROKER_ACCOUNT = "2000999001"
        val SBER = InstrumentUid("e6123145-9665-43e0-8413-cd61b8aa9b13")
        val OP_TS: Instant = Instant.now().minus(1, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val KEY_RATE_DATE: LocalDate = LocalDate.parse("2026-10-27")
        val BROKER = FakeBroker()
        val MOEX = FakeMoex()
        /** `ScheduledTask.toString()` of the job: the scheduled method's qualified name. */
        val JOB_RUN = DailyCollectionJob::class.java.name + ".run"

        fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    }
}
