package ru.enzolu.invest

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.net.URI
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset.UTC
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.context.bean.override.convention.TestBean
import ru.enzolu.invest.DailyDigestIntegrationTest.FakeSender
import ru.enzolu.invest.DailyDigestIntegrationTest.IdleTelegramApi
import ru.enzolu.invest.DailyDigestIntegrationTest.NoCallBroker
import ru.enzolu.invest.DailyDigestIntegrationTest.NoCallCbr
import ru.enzolu.invest.DailyDigestIntegrationTest.NoCallMoex
import ru.enzolu.invest.config.DailyDigestConfig
import ru.enzolu.invest.config.DailyDigestProperties
import ru.enzolu.invest.config.TelegramProperties
import ru.enzolu.invest.config.TinvestProperties
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.CorporateEventsSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.digest.run.RunReply
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.port.CorporateEventsSource
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.llm.OmniRouteDecisionAdapter
import ru.enzolu.invest.schedule.CorporateEventsJob
import ru.enzolu.invest.schedule.DailyDigestJob
import ru.enzolu.invest.schedule.DigestJobActions
import ru.enzolu.invest.schedule.DigestJobScheduler
import ru.enzolu.invest.schedule.QueuedCorporateWorker
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.telegram.CommandRouter

@SpringBootTest(properties = [
    "invest.tinvest.token=test-token",
    // Even miswired source ports must not resolve public endpoints in this test.
    "invest.tinvest.target=127.0.0.1:9",
    "invest.market.moex-base-url=http://127.0.0.1:9",
    "invest.market.cbr-base-url=http://127.0.0.1:9",
    "invest.telegram.enabled=true",
    "invest.telegram.bot-token=123456:test-token",
    "invest.telegram.chat-id=1001",
    "invest.telegram.base-url=http://127.0.0.1:9",
    "invest.corporate-events.enabled=true",
    "invest.corporate-events.cron=-",
    "invest.schedule.collection-cron=-",
    "invest.market.sync-on-startup=false",
    "invest.digest.automatic-enabled=false",
    "invest.digest.omniroute.enabled=false",
])
@Import(PostgresTestcontainer::class, CorporateCalendarIntegrationTest.Fakes::class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CorporateCalendarIntegrationTest @Autowired constructor(
    private val context: ApplicationContext,
    private val runner: DigestRunner,
    private val store: DigestRunStore,
    private val router: CommandRouter,
    private val sender: FakeSender,
    private val source: FakeCorporateSource,
    private val corporateRepository: FailableCorporateRepository,
    private val transport: CapturingOmniRoute,
    private val accounts: AccountRepository,
    private val instruments: InstrumentRepository,
    private val ratings: IssueRatingRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val bars: MarketBarRepository,
    private val keyRates: KeyRateRepository,
    private val schedules: BondScheduleRepository,
    private val jdbc: JdbcClient,
    private val portfolio: PortfolioSync,
    private val analysis: PortfolioAnalysis,
    private val market: MarketOverview,
    private val policy: PolicySource,
    private val overrides: OverridesSource,
    private val broker: NoCallBroker,
    private val moex: NoCallMoex,
    private val cbr: NoCallCbr,
) {
    @TestBean(name = "corporateEventsWorker", methodName = "queuedWorker")
    private var worker: ExecutorService? = null

    @TestBean(name = "dailyDigestJob", methodName = "idleDigestJob", enforceOverride = true)
    private var digestJob: DailyDigestJob? = null

    @BeforeEach
    fun drainCorporateReadiness() {
        val queue = worker as QueuedCorporateWorker
        // Finish the readiness run against the empty database before making fixtures visible.
        queue.pending shouldBe 1
        queue.runNext()
        source.calls.size shouldBe 0
    }

    @Test
    fun `enabled calendar refreshes after fixtures and keeps provider context structured`() {
        context.getBeansOfType(CorporateEventsSync::class.java).size shouldBe 1
        val job = context.getBean(CorporateEventsJob::class.java)
        val queue = worker as QueuedCorporateWorker
        // Empty storage would trigger a broker refresh on the explicit command.
        router.handle("Мои дивиденды?")
        broker.calls.get() shouldBe 0
        seedSyntheticPortfolio()

        job.scheduled()
        queue.runNext()
        val callsAfterRefresh = source.calls.toList()
        callsAfterRefresh shouldBe listOf(CorporateKey(HELD, CorporateKind.REPORT))
        val report = corporateRepository.history(callsAfterRefresh.toSet(), NOW).getValue(callsAfterRefresh.single()).single()
        report.completedAt shouldBe NOW
        report.rows.orEmpty().size shouldBe 4

        router.handle("/help") shouldContain "/calendar"
        router.handle("/help") shouldContain "/dividends"
        router.handle("/help") shouldContain "/income"
        val calendar = router.handle("/calendar")
        calendar shouldContain "08.12.2026 19:09 МСК"
        calendar shouldContain "08.12.2026 · купон · сумма неизвестна"
        calendar shouldContain "08.12.2026 · дата реестра"
        calendar shouldContain "07.01.2027 · публикация отчёта по графику"
        calendar shouldNotContain "08.01.2027"
        calendar shouldContain "Основной &lt;счёт&gt;"
        for (excluded in listOf("ЦФА в календаре", "Песочница", "Закрытый счёт", "private-account-")) {
            calendar shouldNotContain excluded
        }
        val summary = router.handle("/dividends")
        router.handle("Сколько дивидендов я получил?") shouldBe summary
        summary shouldContain "Декабрь 2026"
        summary shouldContain "RUB: +12,00 ₽"
        summary shouldNotContain "Последний день покупки"
        summary shouldNotContain "77,00 ₽"
        val dividends = router.callback("details", "n1:dividend_details")!!.invoke()!!.html
        dividends shouldContain "Проданная &amp; акция"
        dividends shouldContain "Оценка по счёту: 15,00 ₽"
        dividends shouldContain "по снимку за последний день покупки"
        dividends shouldContain "По операциям на 04.12.2026"
        dividends shouldContain "Остаток сверен по снимкам"
        dividends shouldNotContain "77,00 ₽"
        val readsBeforeIncome = corporateRepository.readCounts
        val history = router.callback("history", "n1:dividend_history")!!.invoke()!!.html
        history shouldContain "01.12.2026 · SOLD · +12,00 ₽"
        history shouldNotContain "7,00 ₽"
        corporateRepository.readCounts shouldBe readsBeforeIncome
        val income = router.handle("/income")
        income shouldContain "Денежный счёт"
        income shouldContain "RUB: дивиденды +12,00 ₽ · купоны +7,00 ₽"
        income shouldNotContain "оценка по счёту"
        income shouldContain "Выплаты после расходов: +19,00 ₽"
        income shouldContain "Итог: нет полной оценки"
        val oneDay = router.handle("/income 08.12.2026 08.12.2026")
        oneDay shouldContain "Выплаты после расходов: +7,00 ₽"
        oneDay shouldNotContain "+12,00 ₽"
        oneDay shouldNotContain "ЦФА"
        oneDay shouldNotContain "private-account-"
        corporateRepository.readCounts shouldBe readsBeforeIncome

        router.handle(120L, "/digest") shouldBe null
        val delivered = sender.sent.toList()
        val preview = delivered.joinToString("\n")
        preview shouldContain "Предварительная сводка"
        preview shouldContain "−1,00 % до налогов, если было право на выплату."
        preview shouldContain "22.12.2026 · публикация отчёта по графику"
        preview shouldContain "22.12.2026 купон CORPBOND 11,00 ₽"
        preview shouldNotContain "23.12.2026"
        preview shouldContain "Комментарий модели"
        delivered.all { it.length <= 4096 } shouldBe true
        val enabledBody = transport.bodies.single()
        val text = enabledBody.decodeToString()
        text shouldContain "CLOSE_CHANGE"
        text shouldContain "corporateEvents"
        text shouldContain "ADJUSTED_CLOSE"
        text shouldContain "RECONSTRUCTED"
        for (local in listOf("private-account-", "internal repository detail", "https://")) {
            text shouldNotContain local
        }
        val archive = verifyArchive(delivered)

        val readsBeforeReplay = corporateRepository.readCounts
        router.handle(120L, "/digest") shouldBe null
        corporateRepository.readCounts shouldBe readsBeforeReplay
        sender.sent shouldBe delivered
        transport.bodies.size shouldBe 1
        source.calls shouldBe callsAfterRefresh

        corporateRepository.failReads = true
        router.handle("/income") shouldBe income
        corporateRepository.readCounts shouldBe readsBeforeReplay
        router.handle(121L, "/digest") shouldBe null
        val fallback = sender.sent.drop(delivered.size).joinToString("\n")
        fallback shouldContain "Не удалось прочитать данные по акциям."
        fallback shouldContain "Всего: 3 140,00 ₽"
        fallback shouldContain "22.12.2026 купон CORPBOND 11,00 ₽"
        fallback shouldNotContain "Ближайшие 14 дней по акциям"
        fallback shouldNotContain "synthetic private failure"
        transport.bodies.size shouldBe 2
        val failedBody = transport.bodies[1].decodeToString()
        failedBody shouldContain "corporateEvents"
        failedBody shouldContain "READ_FAILED"
        failedBody shouldNotContain "synthetic private failure"
        verifyArchive(delivered) shouldBe archive
        jdbc.sql("""
            select count(*) from digest_run r
            where run_date = :day and status = 'SENT' and role = 'PREVIEW'
              and archive ->> 'schemaVersion' = '2'
              and exists (select 1 from jsonb_array_elements(archive #> '{factSheet,corporate}') e
                          where e #>> '{values,warningCode}' = 'READ_FAILED')
        """.trimIndent()).param("day", TODAY).query(Long::class.java).single() shouldBe 1L

        val readsBeforeDisabled = corporateRepository.readCounts
        val disabledPreview = runWithoutCorporateReader()
        disabledPreview shouldContain "22.12.2026 купон CORPBOND 11,00 ₽"
        disabledPreview shouldContain "Комментарий модели"
        disabledPreview shouldNotContain "по акциям"
        transport.bodies.size shouldBe 3
        transport.bodies[2].decodeToString() shouldContain "corporateEvents"
        transport.bodies[2].decodeToString() shouldNotContain "ADJUSTED_CLOSE"
        transport.bodies[2].decodeToString() shouldNotContain "READ_FAILED"
        corporateRepository.readCounts shouldBe readsBeforeDisabled
        jdbc.sql("""
            select count(*) from digest_run
            where run_date = :day and status = 'SENT' and role = 'PREVIEW'
              and archive ->> 'schemaVersion' = '1'
              and not jsonb_exists(archive -> 'factSheet', 'corporate')
        """.trimIndent()).param("day", TODAY).query(Long::class.java).single() shouldBe 1L

        schedules.upsert(BondSchedule("CORPBOND", CurrencyCode.RUB, emptyList(), emptyList(),
            listOf(Offer(TODAY.plusDays(2), null, null)), NOW))
        val isin = "RU0009029540"
        instruments.upsert(instrument(BOND, "CORPBOND", "Облигация", InstrumentType.BOND).copy(isin = isin))
        val old = IssueRating("НКР", "A+.ru", TODAY.minusDays(10), "TBND", "NW")
        val downgrade = old.copy(grade = "A.ru", published = TODAY, action = "DG")
        ratings.append(RatingCheck(isin, NOW.minusSeconds(86400), listOf(old)))
        ratings.append(RatingCheck(isin, NOW, listOf(downgrade)))
        ratings.append(RatingCheck(isin, NOW.plusSeconds(1), null))
        keyRates.saveAll(listOf(KeyRate(TODAY.minusDays(1), BigDecimal("17"))))
        bars.saveAll(listOf(DailyBar("IMOEX", "SNDX", TODAY.minusDays(1), BigDecimal("2500"), QuoteUnit.POINTS, null)))
        val events = router.handle("/news events")
        events shouldContain "IMOEX · +12,00 %"
        events shouldContain "Значения совпали"
        events shouldContain "Значения расходятся"
        events shouldContain "2501 → 2800"
        events shouldContain "Ключевая ставка ЦБ · 17 % → 16,5 %"
        events shouldContain "CORPBOND · понижение рейтинга"
        events shouldContain "НКР · A+.ru → A.ru"
        events shouldContain "CORPBOND · оферта 10.12.2026"
        events shouldContain "Проверка неполная"
        events shouldNotContain "Календарь акций отключён"
        events shouldNotContain "synthetic private failure"
        transport.bodies.size shouldBe 3
        source.calls shouldBe callsAfterRefresh
        broker.calls.get() shouldBe 0
        moex.calls shouldBe 0
        cbr.calls shouldBe 0
    }

    @Test
    fun `enabled runner recovers an unsent version one part without rebuilding or refetching`() {
        seedSyntheticPortfolio()
        val html = "<b>Сохранённая сводка</b>\nПроверка &amp; результат: 15 ₽"
        val runId = requireNotNull(store.tryWithDate(TODAY) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, NOW.minusSeconds(60), sender.destination)
            locked.rendered(run.id, DigestArchive(
                facts = FactSheet(TODAY, NOW.minusSeconds(60), emptyList(), emptyList(), emptyList(),
                    emptySet(), emptyList(), null, false),
                promptVersion = null,
                commentary = Commentary.Absent(NoCommentary.DISABLED),
            ), listOf(html))
            run.id
        })
        val before = storedPart(runId)
        before.runStatus shouldBe "RENDERED"
        before.partStatus shouldBe "PENDING"
        before.messageId shouldBe null
        before.version shouldBe "1"
        before.hasCorporate shouldBe false
        before.html shouldBe html
        val readsBeforeRecovery = corporateRepository.readCounts
        val sourceCalls = source.calls.toList()
        val providerCalls = transport.bodies.size
        sender.sent shouldBe emptyList()

        runner.recover()
        runner.recover()

        sender.sent shouldBe listOf(html)
        sender.finalParts shouldBe listOf(true)
        storedPart(runId) shouldBe before.copy(runStatus = "SENT", partStatus = "SENT", messageId = 721L)
        corporateRepository.readCounts shouldBe readsBeforeRecovery
        source.calls shouldBe sourceCalls
        transport.bodies.size shouldBe providerCalls
        broker.calls.get() shouldBe 0
        moex.calls shouldBe 0
        cbr.calls shouldBe 0
        (worker as QueuedCorporateWorker).pending shouldBe 0
    }

    private fun storedPart(runId: Long): StoredPart = jdbc.sql("""
        select r.status as run_status, p.status as part_status, p.message_id, p.html,
            r.archive ->> 'schemaVersion' as version, r.archive::text as archive,
            jsonb_exists(r.archive -> 'factSheet', 'corporate') as corporate
        from digest_run r join digest_message_part p on p.run_id = r.id
        where r.id = :id
    """.trimIndent()).param("id", runId).query { rs, _ ->
        StoredPart(rs.getString("run_status"), rs.getString("part_status"),
            rs.getObject("message_id", Long::class.javaObjectType), rs.getString("html"),
            rs.getString("version"), rs.getString("archive"), rs.getBoolean("corporate"))
    }.single()

    private data class StoredPart(val runStatus: String, val partStatus: String, val messageId: Long?,
        val html: String, val version: String, val archive: String, val hasCorporate: Boolean)

    /** Same wired runner factory and committed inputs, with the absent calendar Spring injects when disabled. */
    private fun runWithoutCorporateReader(): String {
        val disabledSender = FakeSender()
        val runner = context.getBean(DailyDigestConfig::class.java).digestRunner(
            clock = context.getBean(Clock::class.java),
            store = context.getBean(DigestRunStore::class.java),
            history = context.getBean(ru.enzolu.invest.domain.port.RecommendationHistory::class.java),
            bars = bars,
            calendar = context.getBean(TradingCalendar::class.java),
            sync = portfolio,
            analysis = analysis,
            overview = market,
            policy = policy,
            overrides = overrides,
            decisions = context.getBeanProvider(DecisionPort::class.java),
            renderer = context.getBean(DailyDigestRenderer::class.java),
            properties = context.getBean(DailyDigestProperties::class.java),
            telegram = context.getBean(TelegramProperties::class.java),
            research = context.getBean(ResearchCommand::class.java),
            sender = disabledSender,
            fundamentals = context.getBean(ru.enzolu.invest.domain.port.FundamentalsHistory::class.java),
            corporateCalendar = null,
            accounts = accounts,
            shadowOrders = context.getBean(ShadowOrderRepository::class.java),
            sandboxPortfolio = context.getBeanProvider(SandboxPortfolioReader::class.java),
            tinvest = context.getBean(TinvestProperties::class.java),
        )
        runner.manual("synthetic-disabled-calendar-baseline") shouldBe RunReply.Delivered
        return disabledSender.sent.joinToString("\n")
    }

    private fun verifyArchive(delivered: List<String>): String {
        val archive = jdbc.sql("""
            select archive ->> 'schemaVersion' as version, archive ->> 'promptVersion' as prompt,
                archive #>> '{factSheet,capturedAt}' as captured,
                exists (
                    select 1 from jsonb_array_elements(archive #> '{factSheet,corporate}') e
                    join jsonb_array_elements(archive #> '{factSheet,facts}') f
                        on e #>> '{inputs,0}' = f ->> 'id'
                    where e ->> 'role' = 'ADJUSTED_CLOSE' and e ->> 'accountRef' = 'A1'
                        and e ->> 'formula' = '(P1 + D - P0) / P0'
                        and (e #>> '{values,adjustedRatio}')::numeric = -0.01
                        and f ->> 'metric' = 'CLOSE_CHANGE'
                ) as linked_move,
                exists (
                    select 1 from jsonb_array_elements(archive #> '{factSheet,corporate}') e
                    join corporate_check c on (e ->> 'checkId')::bigint = c.id
                    where e ->> 'role' = 'PAYMENT' and e ->> 'subject' like 'H%'
                        and e ->> 'accountRef' = 'A1' and c.uid = :sold
                        and e ->> 'date' = '2026-12-11' and e ->> 'checkedAt' is not null
                        and e #>> '{values,basis}' = 'HISTORICAL'
                ) as sold_payment,
                exists (
                    select 1 from jsonb_array_elements(archive #> '{factSheet,corporate}') e
                    where e ->> 'role' = 'PAYMENT' and e ->> 'accountRef' = 'A1'
                        and e #>> '{values,basis}' = 'RECONSTRUCTED'
                        and e #>> '{values,lastBuy}' = '2026-12-04'
                        and e #>> '{values,anchorAt}' = :anchor
                        and e #>> '{values,reconciledAt}' = :latest
                        and e #>> '{values,snapshotAt}' is null
                        and (e #>> '{values,estimatedAmount}')::numeric = 30
                ) as replayed_payment,
                archive::text as body
            from digest_run where run_date = :day and status = 'SENT' and role = 'PREVIEW'
            order by id limit 1
        """.trimIndent()).param("day", TODAY).param("sold", SOLD.value)
            .param("anchor", NOW.minusSeconds(5 * 86400L).toString()).param("latest", NOW.toString()).query { rs, _ ->
            rs.getString("version") shouldBe "2"
            rs.getString("prompt") shouldBe ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
            rs.getString("captured") shouldBe NOW.toString()
            rs.getBoolean("linked_move") shouldBe true
            rs.getBoolean("sold_payment") shouldBe true
            rs.getBoolean("replayed_payment") shouldBe true
            rs.getString("body")
        }.single()
        jdbc.sql("""
            select p.status, p.message_id, p.html from digest_message_part p
            where p.run_id = (select min(id) from digest_run where run_date = :day)
            order by p.ordinal
        """.trimIndent()).param("day", TODAY).query { rs, _ ->
            rs.getString("status") shouldBe "SENT"
            rs.getLong("message_id") shouldBe 721L
            rs.getString("html")
        }.list() shouldBe delivered
        return archive
    }

    private fun seedSyntheticPortfolio() {
        val held = instrument(HELD, "HELD", "Текущая акция")
        val sold = instrument(SOLD, "SOLD", "Проданная & акция")
        val bond = instrument(BOND, "CORPBOND", "Облигация", InstrumentType.BOND)
        val excluded = instrument(OUTSIDE, "OUTSIDE", "Исключённая акция")
        listOf(held, sold, bond, excluded).forEach(instruments::upsert)
        val main = account("main", "Основной <счёт>")
        val heldBefore = position(held, "10", "100")
        val soldBefore = position(sold, "3", "100")
        val heldNow = position(held, "10", "89")
        val bondPosition = position(bond, "1", "1000")
        snapshot(main, NOW.minusSeconds(5 * 86400L), "900", heldBefore, soldBefore, bondPosition)
        snapshot(main, NOW.minusSeconds(86400), "900", heldBefore, soldBefore, bondPosition)
        snapshot(main, NOW, "1250", heldNow, bondPosition)
        val dfa = account("dfa", "ЦФА в календаре", type = BrokerAccountType.DFA)
        snapshot(dfa, NOW, "0", position(excluded, "1", "100"))
        snapshot(account("cash", "Денежный счёт"), NOW, "200")
        val sandbox = account("sandbox", "Песочница", kind = AccountKind.SANDBOX_SHADOW)
        snapshot(sandbox, NOW, "0", position(excluded, "1", "100"))
        val inactive = account("closed", "Закрытый счёт", active = false)
        snapshot(inactive, NOW, "0", position(excluded, "1", "100"))

        operations.saveAll(listOf(
            operation(main, "sale", SOLD, OperationType.SELL, NOW.minusSeconds(3600), "267", "3"),
            operation(main, "dividend", SOLD, OperationType.DIVIDEND, NOW.minusSeconds(7 * 86400L), "12"),
            operation(main, "coupon", BOND, OperationType.COUPON, NOW.minusSeconds(3600), "7"),
        ))
        bars.saveAll(listOf(
            DailyBar("HELD", "TQBR", TODAY.minusDays(1), BigDecimal("100"), QuoteUnit.CURRENCY, null),
            DailyBar("HELD", "TQBR", TODAY, BigDecimal("89"), QuoteUnit.CURRENCY, null),
            DailyBar("IMOEX", "SNDX", TODAY, BigDecimal("2800"), QuoteUnit.POINTS, null),
            DailyBar("RGBI", "SNDX", TODAY, BigDecimal("110"), QuoteUnit.POINTS, null),
            DailyBar("RGBITR", "SNDX", TODAY, BigDecimal("700"), QuoteUnit.POINTS, null),
            DailyBar("MCFTR", "RTSI", TODAY, BigDecimal("4000"), QuoteUnit.POINTS, null),
        ))
        keyRates.saveAll(listOf(KeyRate(TODAY, BigDecimal("16.5"))))
        schedules.upsert(BondSchedule("CORPBOND", CurrencyCode.RUB, listOf(
            Coupon(TODAY, null, null, null, null),
            Coupon(TODAY.plusDays(14), null, null, BigDecimal("11"), null),
            Coupon(TODAY.plusDays(15), null, null, BigDecimal("13"), null),
        ), emptyList(), emptyList(), NOW))
        // Pre-store the fresh dividend checks. Only the missing report is due under a fixed clock.
        seedDividends(HELD, dividend(-3, -4, 4, "3"), dividend(0, -1, 2, "10"))
        seedDividends(SOLD, dividend(0, -1, 3, "5"), dividend(9, 8, 10, "77"))
    }

    private fun seedDividends(uid: InstrumentUid, vararg rows: DividendRow) {
        val checkedAt = NOW.minusSeconds(60)
        corporateRepository.append(CorporateCheck(CorporateKey(uid, CorporateKind.DIVIDEND),
            EventWindow.of(TODAY, CorporateKind.DIVIDEND), checkedAt, checkedAt, rows.toList()))
    }

    private fun account(key: String, name: String, kind: AccountKind = AccountKind.REAL,
        type: BrokerAccountType = BrokerAccountType.BROKERAGE, active: Boolean = true,
    ): Long = requireNotNull(accounts.upsert(Account(null, "private-account-$key", kind, name, active, type)).id)

    private fun snapshot(id: Long, at: Instant, cash: String, vararg positions: Position) {
        val money = rub(cash)
        val total = positions.fold(money) { acc, position -> acc + position.marketValue }
        snapshots.save(PortfolioSnapshot(id, at.atZone(MOSCOW).toLocalDate(), at, total, money,
            positions.toList(), operationsSynced = true))
    }

    private fun operation(id: Long, key: String, uid: InstrumentUid, type: OperationType, ts: Instant,
        amount: String, pieces: String? = null,
    ) = Operation(key, id, null, ts, type, "OPERATION_TYPE_${type.name}", OperationState.EXECUTED,
        uid, pieces?.toBigDecimal(), null, rub(amount))

    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {
        @Bean @Primary fun corporateTestSource() = FakeCorporateSource()
        @Bean @Primary fun corporateTestNews() = NewsSource { NewsPage(emptyList(), false) }
        @Bean @Primary fun corporateTestPages() = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun observations(window: MarketWindow) = when (window.series) {
                MarketSeries.KEY_RATE -> MarketValues(BigDecimal("17.00"), BigDecimal("16.50"))
                MarketSeries.IMOEX -> MarketValues(BigDecimal("2501"), BigDecimal("2800"))
                else -> null
            }
        }

        @Bean @Primary fun corporateTestClock(): Clock = Clock.fixed(NOW, MOSCOW)
        @Bean @Primary fun corporateTestSender() = FakeSender()
        @Bean @Primary fun corporateTestTelegram() = IdleTelegramApi()
        @Bean @Primary fun corporateTestBroker() = NoCallBroker()
        @Bean @Primary fun corporateTestMoex() = NoCallMoex()
        @Bean @Primary fun corporateTestCbr() = NoCallCbr()
        @Bean @Primary fun corporateTestTradingCalendar() = TradingCalendar { error("preview must not call trading calendar") }
        @Bean(destroyMethod = "close") fun fakeOmniRoute() = CapturingOmniRoute()
        @Bean @Primary fun corporateTestDecisions(transport: CapturingOmniRoute): DecisionPort =
            OmniRouteDecisionAdapter(transport.url, "synthetic-key", "synthetic-model", Duration.ofSeconds(5))

        @Bean @Primary
        fun corporateTestRepository(@Qualifier("jdbcCorporateEventsRepository") repository: CorporateEventsRepository) =
            FailableCorporateRepository(repository)
    }

    class FakeCorporateSource : CorporateEventsSource {
        val calls = mutableListOf<CorporateKey>()
        override fun dividends(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<DividendRow> {
            calls += CorporateKey(uid, CorporateKind.DIVIDEND)
            throw AssertionError("dividends are already fresh")
        }

        override fun reports(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<ReportRow> {
            calls += CorporateKey(uid, CorporateKind.REPORT)
            uid shouldBe HELD
            window shouldBe EventWindow(TODAY.minusDays(14), TODAY.plusDays(90))
            timeout shouldBe Duration.ofSeconds(5)
            return listOf(14L, 15L, 30L, 31L).mapIndexed { index, offset ->
                ReportRow(day(offset), 2026, index + 1, "PERIOD_TYPE_QUARTER")
            }
        }
    }

    class FailableCorporateRepository(private val repository: CorporateEventsRepository) : CorporateEventsRepository by repository {
        var failReads = false
        private var pendingReads = 0
        private var historyReads = 0
        val readCounts get() = ReadCounts(pendingReads, historyReads)

        override fun pending(asOf: Instant): Map<InstrumentUid, LocalDate> {
            pendingReads++
            check(!failReads) { "synthetic private failure" }
            return repository.pending(asOf)
        }

        override fun history(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>> {
            historyReads++
            check(!failReads) { "synthetic private failure" }
            return repository.history(keys, asOf)
        }

        data class ReadCounts(val pending: Int, val history: Int)
    }

    class CapturingOmniRoute : AutoCloseable {
        val bodies = CopyOnWriteArrayList<ByteArray>()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/chat/completions") { request ->
                try {
                    bodies += request.requestBody.readAllBytes()
                    request.responseHeaders.set("Content-Type", "application/json")
                    request.sendResponseHeaders(200, RESPONSE.size.toLong())
                    request.responseBody.write(RESPONSE)
                } finally {
                    request.close()
                }
            }
            start()
        }
        val url: URI = URI("http://127.0.0.1:${server.address.port}/v1")
        override fun close() = server.stop(0)
    }

    /** Runner remains real; no background recovery can claim the seeded row before the test calls it. */
    private object IdleDigestScheduler : DigestJobScheduler {
        override fun initialize() = Unit
        override fun start(task: () -> Unit) = Unit
        override fun fixedDelay(delay: Duration, task: () -> Unit) = Unit
        override fun cron(expression: String, zone: ZoneId, task: () -> Unit) = Unit
        override fun close() = Unit
    }

    companion object {
        private val NOW = Instant.parse("2026-12-08T16:09:00Z")
        private val TODAY = LocalDate.parse("2026-12-08")
        private val HELD = InstrumentUid("calendar-held")
        private val SOLD = InstrumentUid("calendar-sold")
        private val BOND = InstrumentUid("calendar-bond")
        private val OUTSIDE = InstrumentUid("calendar-outside")
        private val RESPONSE = """
            {"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"{\"noMaterialChange\":false,\"headline\":[{\"text\":\"Сохранённый факт [F1] проверен\",\"evidence\":[\"F1\"]}],\"changes\":[],\"watch\":[],\"trades\":[]}"}}]}
        """.trimIndent().encodeToByteArray()

        @JvmStatic fun queuedWorker(): ExecutorService = QueuedCorporateWorker()

        @JvmStatic fun idleDigestJob(): DailyDigestJob = DailyDigestJob(
            actions = object : DigestJobActions {
                override fun recover() = Unit
                override fun automatic(kind: DigestRunKind) = error("digest automation must be off")
            },
            automaticEnabled = false,
            clock = Clock.fixed(NOW, MOSCOW),
            schedulerFactory = { IdleDigestScheduler },
        )

        @JvmStatic @DynamicPropertySource
        fun policyFiles(registry: DynamicPropertyRegistry) = DailyDigestIntegrationTest.policyFiles(registry)
        private fun day(offset: Long) = TODAY.plusDays(offset).atStartOfDay(UTC).toInstant()
        private fun rub(value: String) = Money.of(value, CurrencyCode.RUB)
        private fun dividend(record: Long, lastBuy: Long, payment: Long, amount: String) = DividendRow(
            day(record), rub(amount), day(lastBuy), day(payment), type = "Regular Cash")
        private fun instrument(uid: InstrumentUid, code: String, name: String, type: InstrumentType = InstrumentType.SHARE) =
            Instrument(uid, code, code, if (type == InstrumentType.BOND) "TQCB" else "TQBR", null, type, name, null, 1,
                CurrencyCode.RUB, if (type == InstrumentType.BOND) rub("1000") else null, emptySet(), null, NOW,
                shareType = ShareType.COMMON.takeIf { type == InstrumentType.SHARE })
        private fun position(instrument: Instrument, quantity: String, price: String) = Position(instrument.uid,
            quantity.toBigDecimal(), rub(price) * quantity.toBigDecimal(), rub(price), rub(price),
            if (instrument.type == InstrumentType.BOND) rub("0") else null, null)
    }
}
