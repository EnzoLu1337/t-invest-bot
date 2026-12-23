package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(properties = [
    "invest.tinvest.token=test-token",
    "invest.tinvest.target=127.0.0.1:9",
    "invest.telegram.enabled=true",
    "invest.telegram.bot-token=123456:test-token",
    "invest.telegram.chat-id=1001",
    "invest.telegram.base-url=http://127.0.0.1:9",
    "invest.market.sync-on-startup=false",
    "invest.schedule.collection-cron=-",
    "invest.digest.automatic-enabled=false",
    "invest.digest.omniroute.enabled=false",
    "invest.corporate-events.enabled=false",
    "invest.corporate-events.cron=-",
])
@Import(PostgresTestcontainer::class, PortfolioReviewIntegrationTest.Fakes::class)
class PortfolioReviewIntegrationTest @Autowired constructor(
    private val review: PortfolioReviewService,
    private val accounts: AccountRepository,
    private val instruments: InstrumentRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val bars: MarketBarRepository,
    private val keyRates: KeyRateRepository,
    private val fxRates: FxRateRepository,
    private val curve: GCurveRepository,
    private val dataSource: javax.sql.DataSource,
    private val broker: NoCallBroker,
) {
    @Test
    fun `review persists a report through postgres without broker writes`() {
        seedPortfolio()

        val result = review.start(ReviewRequest(TEST_NOW, includeMarketNews = false, includeCandidates = false))

        result.status shouldBe ReviewRunStatus.SUCCEEDED
        review.read(result.runId) shouldBe result
        broker.calls.get() shouldBe 0
        JdbcClient.create(dataSource).sql(
            "select kind, role, status from digest_run where id = :id",
        ).param("id", result.runId).query { rs, _ ->
            Triple(rs.getString("kind"), rs.getString("role"), rs.getString("status"))
        }.single() shouldBe Triple("REVIEW", "REVIEW", "SENT")
    }

    private fun seedPortfolio() {
        val account = accounts.upsert(Account(
            null, "portfolio-review-${System.identityHashCode(this)}", AccountKind.REAL,
            "Synthetic review account", true, BrokerAccountType.BROKERAGE,
        ))
        instruments.upsert(Instrument(
            UID, "review-figi", "REVIEW", "TQBR", null, InstrumentType.SHARE,
            "Synthetic review instrument", null, 1, CurrencyCode.RUB, null, emptySet(),
            null, TEST_NOW,
        ))
        snapshots.save(PortfolioSnapshot(
            accountId = requireNotNull(account.id), tradingDate = TEST_DATE, takenAt = TEST_NOW,
            operationsSynced = true, totalValue = Money.of("100000", CurrencyCode.RUB),
            cash = Money.of("10000", CurrencyCode.RUB), positions = listOf(
                Position(UID, BigDecimal("300"), Money.of("90000", CurrencyCode.RUB),
                    Money.of("300", CurrencyCode.RUB), Money.of("280", CurrencyCode.RUB), null, null),
            ),
        ))
        bars.saveAll(listOf(
            DailyBar("REVIEW", "TQBR", TEST_DATE, BigDecimal("300"), QuoteUnit.CURRENCY, BigDecimal("1000000")),
            DailyBar("IMOEX", "SNDX", TEST_DATE, BigDecimal("2800"), QuoteUnit.POINTS, null),
            DailyBar("RGBI", "SNDX", TEST_DATE, BigDecimal("110"), QuoteUnit.POINTS, null),
            DailyBar("RGBITR", "SNDX", TEST_DATE, BigDecimal("700"), QuoteUnit.POINTS, null),
            DailyBar("MCFTR", "RTSI", TEST_DATE, BigDecimal("4000"), QuoteUnit.POINTS, null),
        ))
        keyRates.saveAll(listOf(KeyRate(TEST_DATE, BigDecimal("16.5"))))
        fxRates.saveAll(listOf(
            OfficialFx(TEST_DATE, CurrencyCode.USD, BigDecimal("90")),
            OfficialFx(TEST_DATE, CurrencyCode.CNY, BigDecimal("12")),
            OfficialFx(TEST_DATE, CurrencyCode("EUR"), BigDecimal("98")),
        ))
        curve.saveAll(listOf(1, 3, 5, 10).map {
            GCurvePoint(TEST_DATE, BigDecimal(it), BigDecimal("16.5"))
        })
    }

    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {
        @Bean @Primary
        fun reviewClock(): Clock = Clock.fixed(TEST_NOW, MOSCOW)

        @Bean @Primary
        fun reviewSender(): DigestSender = object : DigestSender {
            override val destination = "a".repeat(64)
            override fun send(html: String, finalPart: Boolean) = SendOutcome.Accepted(1)
        }

        @Bean @Primary
        fun reviewCalendar(): TradingCalendar = TradingCalendar { MarketSession.Trading(TEST_NOW) }

        @Bean @Primary
        fun reviewDecision(): DecisionPort = DecisionPort { request ->
            val fact = request.facts.first()
            Commentary.Valid(DecisionSet(
                noMaterialChange = false,
                headline = listOf(EvidenceStatement("Снимок проверен [${fact.id}]", listOf(fact.id))),
                changes = emptyList(),
                watch = emptyList(),
            ))
        }

        @Bean @Primary
        fun reviewBroker() = NoCallBroker()

        @Bean @Primary
        fun reviewMoex(): MoexPort = object : MoexPort {
            override fun history(market: ru.enzolu.invest.domain.market.MoexMarket, board: String, secid: String,
                from: LocalDate, till: LocalDate): List<DailyBar> = emptyList()
            override fun gCurve(date: LocalDate) = emptyList<ru.enzolu.invest.domain.market.GCurvePoint>()
            override fun bondSchedule(secid: String) = BondSchedule(
                secid, CurrencyCode.RUB, emptyList(), emptyList(), emptyList(), TEST_NOW,
            )
            override fun securityInfo(secid: String) = null
        }

        @Bean @Primary
        fun reviewCbr(): CbrPort = object : CbrPort {
            override fun fxRates(date: LocalDate) = emptyList<ru.enzolu.invest.domain.market.OfficialFx>()
            override fun keyRates(from: LocalDate, till: LocalDate) = emptyList<ru.enzolu.invest.domain.market.KeyRate>()
        }

        @Bean @Primary
        fun reviewTelegramApi() = object : ru.enzolu.invest.telegram.api.TelegramApi {
            override fun getUpdates(offset: Long?, timeoutSeconds: Int) = CountDownLatch(1).await().let { emptyList<ru.enzolu.invest.telegram.api.Update>() }
            override fun setMyCommands(chatId: Long, commands: List<ru.enzolu.invest.telegram.api.BotCommand>) = Unit
            override fun answerCallbackQuery(id: String, text: String?) = Unit
            override fun sendMessage(chatId: Long, html: String, markup: ru.enzolu.invest.telegram.api.Markup?) = 1L
            override fun editMessage(chatId: Long, messageId: Long, html: String, markup: ru.enzolu.invest.telegram.api.Markup.Inline?) = Unit
            override fun removeButtons(chatId: Long, messageId: Long) = Unit
        }
    }

    class NoCallBroker : BrokerPort {
        val calls = AtomicInteger()
        private fun unexpected(): Nothing {
            calls.incrementAndGet()
            error("review integration must not call broker")
        }
        override fun accounts() = unexpected()
        override fun portfolio(account: Account) = unexpected()
        override fun operations(account: Account, from: Instant, to: Instant) = unexpected()
        override fun instrument(uid: InstrumentUid) = unexpected()
        override fun findInstrument(ticker: String) = unexpected()
        override fun lastPrice(uid: InstrumentUid) = unexpected()
    }

    companion object {
        private val UID = InstrumentUid("review-integration-instrument")
        private val TEST_DATE = LocalDate.parse("2026-12-23")
        private val TEST_NOW = Instant.parse("2026-12-23T16:00:00Z")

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
    }
}
