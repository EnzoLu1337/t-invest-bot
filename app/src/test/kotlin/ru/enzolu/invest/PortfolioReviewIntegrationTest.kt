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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.digest.run.RunReply
import ru.enzolu.invest.digest.evaluation.RecommendationEvaluationReport
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.storage.JdbcRecommendationHistory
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
    private val policies: PolicySource,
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
        ledger.calls(TEST_DATE).single().task.name shouldBe "REVIEW"
        endpoint.rejectNext = true
        val rejected = review.start(ReviewRequest(TEST_NOW, includeCandidates = false))
        rejected.coverage shouldBe ReviewCoverage.PARTIAL
        rejected.news?.exchange?.name shouldBe "RECENT"
        rejected.news?.centralBank?.name shouldBe "EMPTY"
        rejected.analysis shouldBe null
        rejected.status shouldBe ReviewRunStatus.BLOCKED
        rejected.blockedReason shouldBe "VALIDATION_FAILED"
        rejected.validationFailure?.code shouldBe "HEADLINE_COUNT"
        review.read(rejected.runId)?.transport?.name shouldBe "RECEIVED"
        review.read(rejected.runId)?.validationFailure shouldBe rejected.validationFailure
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

    @Test
    fun `expiry without a fill survives review publication and both evaluation views`() {
        checkClosedReview(CloseReason.EXPIRED, 20, "EXPIRED", "Срок истёк")
    }

    @Test
    fun `invalidation without a fill survives review publication and both evaluation views`() {
        checkClosedReview(CloseReason.INVALIDATED, 10, "INVALIDATED", "Условие отмены выполнено")
    }

    private fun checkClosedReview(reason: CloseReason, daysAgo: Long, status: String, description: String) {
        val day = TEST_DATE.minusDays(daysAgo)
        val now = day.atTime(19, 15).atZone(MOSCOW).toInstant()
        val previous = day.minusDays(2)
        val issued = previous.atTime(19, 15).atZone(MOSCOW).toInstant()
        val uid = InstrumentUid("test-${reason.name}")
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, BigDecimal("2000"), BigDecimal("1000"),
            BigDecimal("5000"), BigDecimal("1000"), issued, "MCFTR", BigDecimal("500"), Confidence.HIGH, false, false)
        val validUntil = if (reason == CloseReason.EXPIRED) day.minusDays(1) else day.plusDays(2)
        val draft = RecommendationDraft(uid, "SYNTH", Advice.BUY, InvestmentThesis(Stance.POSITIVE, "Рост", null, 30),
            validUntil, listOf("F1"), "Оценка", "Риск", "Данные ограничены", trade = terms)
        val fact = Fact("F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal("1000"), FactUnit.MONEY, CurrencyCode.RUB),
            FactSource.TINVEST, previous, observedAt = issued)
        val sheet = FactSheet(previous, issued, emptyList(), emptyList(), listOf(fact), emptySet(), emptyList(), null, false)
        val archive = DigestArchive(sheet, null, Commentary.Absent(NoCommentary.DISABLED))
        val id = requireNotNull(store.tryWithDate(previous) { locked ->
            val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, issued, "a".repeat(64))
            locked.publishReview(run.id, archive.copy(recommendations = listOf(draft)), issued)
            run.id
        })
        requireNotNull(store.tryWithDate(day) { locked ->
            val run = locked.start(DigestRunKind.REVIEW, DigestRole.REVIEW, now, "a".repeat(64))
            locked.publishReview(run.id, archive.copy(facts = sheet.copy(date = day, capturedAt = now),
                tradeCloses = listOf(TradeClose(id, uid, now, null, null, reason))), now)
        })

        val history = JdbcRecommendationHistory(JdbcClient.create(dataSource))
        history.issuedDetailed(previous, day.minusDays(1)).single { it.runId == id }.closed shouldBe false
        history.issuedDetailed(previous, day).single { it.runId == id }.closed shouldBe true
        history.executedBuys(setOf(uid), day) shouldBe emptyList()
        val asOf = Clock.fixed(now, MOSCOW)
        val report = RecommendationEvaluationReport(history, instruments, bars, asOf)
        report.snapshot(previous, day).recommendations.single { it.runId == id }.currentStatus shouldBe status
        val web = ru.enzolu.invest.config.WebAppConfig().webEvaluationSource(report, asOf).read(3)
        web.recommendations.single { it.code == "SYNTH" }.currentStatus shouldBe status
        report.render(3).contains(description) shouldBe true
    }

    @ParameterizedTest
    @ValueSource(strings = ["TEST", "TEST@LOCAL"])
    fun `validated hold and fresh bond reminder survive a single review publication and reload`(code: String) {
        val day = TEST_DATE.minusDays(30)
        val now = day.atTime(19, 15).atZone(MOSCOW).toInstant()
        val asOf = Clock.fixed(now, MOSCOW)
        val uid = InstrumentUid("test-review-bond")
        val total = Fact("F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal("1000"), FactUnit.MONEY, CurrencyCode.RUB),
            FactSource.TINVEST, day, accountRef = "A1")
        val event = Fact("F2", FactMetric.EVENT_DATE, FactValue.Day(day.plusDays(5)), FactSource.MOEX_ISS,
            day, fetchedAt = now.minusSeconds(1), accountRef = "A1", instrumentRef = "I1", dimension = "OFFER")
        val holding = DigestHolding("I1", code, listOf("F2"))
        val account = DigestAccount("A1", BrokerAccountType.BROKERAGE, day, now, listOf("F1"), listOf(holding), emptySet())
        val policy = (policies.load() as PolicyLoad.Loaded).policy
        val sheet = FactSheet(day, now, listOf(account), listOf(DigestInstrument("I1", code, "TEST")),
            listOf(total, event), emptySet(), emptyList(), policy.status, true)
        val input = DigestInput(sheet, policy, emptyMap(), instrumentUids = mapOf("I1" to uid))
        val statement = EvidenceStatement("Оставляем бумагу до события [F2]", listOf("F2"))
        val hold = ReviewDecision(ReviewAction.HOLD, "A1", "I1", reason = statement,
            counterArgument = statement.copy(text = "Условия могут измениться"),
            uncertainty = statement.copy(text = "Нужно проверить дату"))
        val jdbc = JdbcClient.create(dataSource)
        val history = JdbcRecommendationHistory(jdbc)
        val service = PortfolioReviewService(asOf, store, { input }, DecisionPort { request ->
            request.instrumentCodes["I1"] shouldBe if (code == "TEST") "TEST" else ""
            request.heldInstrumentRefs shouldBe setOf("I1")
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Портфель проверен [F1]", listOf("F1"))),
                emptyList(), emptyList(), review = listOf(hold)))
        }, "a".repeat(64), history = history)

        val result = service.start(ReviewRequest(now, includeMarketNews = false, includeCandidates = false))

        result.status shouldBe ReviewRunStatus.SUCCEEDED
        val rows = history.issuedDetailed(day, day).filter { it.runId == result.runId }
        rows.single().draft.code shouldBe code
        rows.single().draft.blocks shouldBe setOf("REVIEW_ACTION")
        rows.count { it.draft.uid == uid } shouldBe 1
        rows.single().draft.action shouldBe Advice.HOLD
        rows.single().draft.trade shouldBe null
        val reopened = PortfolioReviewService(asOf, store, { error("unexpected rebuild") }, null, "a".repeat(64))
        val saved = requireNotNull(reopened.read(result.runId))
        saved shouldBe result
        saved.decisions.single().reason.text.contains("Оставляем бумагу") shouldBe true
        saved.display.assessment.single { it.startsWith("$code · A1 · ") }
            .contains("превышение лимита по позиции не подтверждено") shouldBe true
        saved.reminders.single().contains("Условия оферты") shouldBe true
        jdbc.sql("select archive #>> '{runState,reminders,0,reason}' from digest_run where id = :id")
            .param("id", result.runId).query(String::class.java).single().contains("Условия оферты") shouldBe true
    }

    @Test
    fun `mixed watch evidence stays local to the observation and outside performance in both clients`() {
        val day = TEST_DATE.minusDays(50)
        val now = day.atTime(19, 15).atZone(MOSCOW).toInstant()
        val asOf = Clock.fixed(now, MOSCOW)
        val total = Fact("F1", FactMetric.TOTAL, FactValue.Decimal(BigDecimal("1000"), FactUnit.MONEY, CurrencyCode.RUB),
            FactSource.TINVEST, day, accountRef = "A1")
        val primary = Fact("F2", FactMetric.BOND_YIELD, FactValue.Decimal(BigDecimal("10"), FactUnit.PERCENT),
            FactSource.MOEX_ISS, day, accountRef = "A1", instrumentRef = "I1")
        val other = primary.copy(id = "F3", instrumentRef = "I2", value = FactValue.Decimal(BigDecimal("20"), FactUnit.PERCENT))
        val account = DigestAccount("A1", BrokerAccountType.BROKERAGE, day, now, listOf("F1"),
            listOf(DigestHolding("I1", "ONE", listOf("F2")), DigestHolding("I2", "TWO", listOf("F3"))), emptySet())
        val policy = (policies.load() as PolicyLoad.Loaded).policy
        val sheet = FactSheet(day, now, listOf(account),
            listOf(DigestInstrument("I1", "ONE", "One"), DigestInstrument("I2", "TWO", "Two")),
            listOf(total, primary, other), emptySet(), emptyList(), policy.status, true)
        val input = DigestInput(sheet, policy, emptyMap(),
            instrumentUids = mapOf("I1" to InstrumentUid("first"), "I2" to InstrumentUid("second")))
        val watch = ReviewDecision(ReviewAction.WATCH, "A1", "I1",
            reason = EvidenceStatement("Сравним доходности [F2] и [F3]", listOf("F2", "F3")),
            counterArgument = EvidenceStatement("Стоимость портфеля может измениться", listOf("F1")),
            uncertainty = EvidenceStatement("Нужно проверить условия", listOf("F2")))
        val prepared = input.withReviewCandidates(emptyList(), "Отбор ещё идёт")
        val result = PortfolioReviewService(asOf, store, { prepared }, DecisionPort {
            Commentary.Valid(DecisionSet(false, listOf(EvidenceStatement("Портфель проверен [F1]", listOf("F1"))),
                emptyList(), emptyList(), review = listOf(watch)))
        }, "a".repeat(64)).start(ReviewRequest(now, includeMarketNews = false))
        result.status shouldBe ReviewRunStatus.SUCCEEDED
        result.display.summary(1).contains("Только наблюдения") shouldBe true
        result.display.summary(1).contains("Отбор ещё идёт") shouldBe true
        result.display.summary(1).contains("превышение лимита по позиции не подтверждено") shouldBe true
        store.reviewReport(result.runId)!!.report.display.summary(1) shouldBe result.display.summary(1)
        val jdbc = JdbcClient.create(dataSource)
        val report = RecommendationEvaluationReport(JdbcRecommendationHistory(jdbc), instruments, bars, asOf,
            observations = ru.enzolu.invest.storage.JdbcObservationHistory(jdbc))
        val view = ru.enzolu.invest.config.WebAppConfig().webEvaluationSource(report, asOf).read(1)
        view.total shouldBe 0
        view.hitSamples shouldBe 0
        view.benchmarkSamples shouldBe 0
        view.benchmarkHitRate shouldBe null
        view.sandboxPriceSamples shouldBe 0
        view.sandboxPriceAdvantageRub shouldBe null
        val card = view.recommendations.single()
        card.currentStatus shouldBe "OBSERVATION"
        card.officialOrdinal shouldBe null
        card.sandboxExecutions.isEmpty() shouldBe true
        card.supportingFacts.map { it.id } shouldBe listOf("F2")
        card.contextFacts.map { it.id } shouldBe listOf("F1")
        card.comparisonFacts.map { it.id } shouldBe listOf("F3")
        card.comparisonFacts.single().instrumentCode shouldBe "TWO"
        card.comparisonFacts.single().displayValue.contains("%") shouldBe true
        val message = report.render(1)
        message.contains("Наблюдение") shouldBe true
        message.contains("Для сравнения") shouldBe true
        message.contains("TWO") shouldBe true
        message.contains("Общие показатели") shouldBe true
        message shouldNotContain "[F2]"
        message shouldNotContain "[F3]"
        message shouldNotContain "BLOCKED"
        message shouldNotContain "REVIEW_ACTION"
        message shouldNotContain "Sandbox"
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
