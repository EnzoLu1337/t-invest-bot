package ru.enzolu.invest

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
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
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.digest.run.RunReply
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.llm.CallMeter
import ru.enzolu.invest.llm.OmniRouteDecisionAdapter
import tools.jackson.databind.json.JsonMapper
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
    "invest.digest.research-enabled=true",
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
    private val status: ru.enzolu.invest.config.OperationalStatusService,
    private val feed: SyntheticFeed,
    private val endpoint: LocalModel,
    private val ledger: LlmLedger,
    private val store: DigestRunStore,
    private val runner: DigestRunner,
    private val issue: LastIssue,
    private val clock: Clock,
) {
    @Test
    fun `partial review rejection and manual retry survive reload independently of official delivery`() {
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

        feed.reads shouldBe 0
        ledger.calls(TEST_DATE).size shouldBe 1
        endpoint.rejectNext = true
        val rejected = review.start(ReviewRequest(TEST_NOW, includeCandidates = false))
        rejected.coverage shouldBe ReviewCoverage.PARTIAL
        rejected.news?.exchange?.name shouldBe "RECENT"
        rejected.news?.centralBank?.name shouldBe "EMPTY"
        rejected.analysis shouldBe null
        rejected.status shouldBe ReviewRunStatus.BLOCKED
        rejected.blockedReason shouldBe "VALIDATION_FAILED"
        rejected.validationFailure?.code shouldBe "HEADLINE_COUNT"
        rejected.decisions.size shouldBe 0
        review.canRetry(rejected.runId) shouldBe true
        ledger.calls(TEST_DATE).size shouldBe 2
        val retried = review.retry(rejected.runId)
        retried.status shouldBe ReviewRunStatus.SUCCEEDED
        val web = ru.enzolu.invest.config.WebAppConfig().webStatusSource(status).read()
        web.review.runId shouldBe retried.runId
        web.review.title shouldBe retried.display.title
        retried.attempt shouldBe 2
        retried.evidence shouldBe rejected.evidence
        retried.news shouldBe rejected.news
        retried.analysis!!.headline.single().text shouldNotContain "[F"
        retried.analysis!!.headline.single().text shouldNotContain "нет данных"
        feed.reads shouldBe 1
        endpoint.requests.size shouldBe 3
        endpoint.requests[1] shouldBe endpoint.requests[2]
        endpoint.requests[1] shouldNotContain "review-integration-instrument"
        endpoint.requests[1] shouldNotContain "synthetic-private-news"
        ledger.calls(TEST_DATE).size shouldBe 3
        val reopened = PortfolioReviewService(clock, store, { error("unexpected rebuild") }, null, "a".repeat(64))
        reopened.read(rejected.runId)?.validationFailure shouldBe rejected.validationFailure
        reopened.latest() shouldBe retried
        reopened.retry(rejected.runId).blockedReason shouldBe "REVIEW_INPUT_EXPIRED"
        ledger.calls(TEST_DATE).size shouldBe 3
        issue.firstPart() shouldBe null
        runner.automatic(DigestRunKind.SCHEDULED) shouldBe RunReply.Delivered
        issue.firstPart()?.day shouldBe TEST_DATE
        reopened.latest()?.runId shouldBe retried.runId
        ledger.calls(TEST_DATE).size shouldBe 4
        endpoint.requests.size shouldBe 4
        broker.calls.get() shouldBe 0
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

    class SyntheticFeed : NewsSource, CbrEvents, ResearchPages {
        var reads = 0
        override fun headlines() = NewsPage(listOf(Headline(1, "synthetic-private-news", TEST_NOW)), false)
        override fun events(now: Instant) = NewsPage(emptyList(), false)
        override fun rates(source: RateSource) = null
        override fun mirror(item: Headline) = null
        override fun keyTable() = FetchedPage(KEY_TABLE, "23.12.2026 16,50", TEST_NOW).also { reads++ }
    }

    class LocalModel : AutoCloseable {
        private val mapper = JsonMapper.builder().build()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val requests = CopyOnWriteArrayList<String>()
        @Volatile var rejectNext = false
        val url = URI("http://127.0.0.1:${server.address.port}/v1")

        init {
            server.createContext("/v1/chat/completions") { exchange ->
                val request = mapper.readTree(exchange.requestBody)
                val payload = request.path("messages").path(1).path("content").asString()
                requests += payload
                val id = mapper.readTree(payload).path("facts").path(0).path("id").asString()
                val headline = if (rejectNext) "[]" else """[{"text":"Снимок проверен [$id]","evidence":["$id"]}]"""
                rejectNext = false
                val content = """{"noMaterialChange":false,"headline":$headline,"changes":[],"watch":[],"trades":[],"review":[]}"""
                val message = mapOf("role" to "assistant", "content" to content)
                val body = mapper.writeValueAsBytes(mapOf("choices" to listOf(mapOf("finish_reason" to "stop", "message" to message))))
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()
        }

        override fun close() = server.stop(0)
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

        @Bean @Primary fun syntheticFeed() = SyntheticFeed()
        @Bean(destroyMethod = "close") fun localModel() = LocalModel()

        @Bean @Primary
        fun reviewDecision(endpoint: LocalModel, ledger: LlmLedger, clock: Clock): DecisionPort =
            OmniRouteDecisionAdapter(endpoint.url, "test-key", "test-model", meter = CallMeter(ledger, clock, 5))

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
        private val TEST_NOW = Instant.parse("2026-12-23T16:15:00Z")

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
