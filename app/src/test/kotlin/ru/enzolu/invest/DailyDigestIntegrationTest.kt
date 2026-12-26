package ru.enzolu.invest

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.run.DigestRunner

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import javax.sql.DataSource
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BidWindow
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.INTERFAX_BUSINESS
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.InterfaxArticle
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.OfzAuction
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.telegram.CommandRouter
import ru.enzolu.invest.telegram.api.BotCommand
import ru.enzolu.invest.telegram.api.Markup
import ru.enzolu.invest.telegram.api.TelegramApi
import ru.enzolu.invest.telegram.api.Update

@SpringBootTest(properties = [
    "invest.tinvest.token=test-token",
    "invest.tinvest.target=127.0.0.1:9",
    "invest.market.moex-base-url=http://127.0.0.1:9",
    "invest.market.cbr-base-url=http://127.0.0.1:9",
    "invest.telegram.enabled=true",
    "invest.telegram.bot-token=123456:test-token",
    "invest.telegram.chat-id=1001",
    "invest.telegram.base-url=http://127.0.0.1:9",
    "invest.corporate-events.enabled=false",
    "invest.corporate-events.cron=-",
    "invest.market.sync-on-startup=false",
    "invest.market.cpi-moves[0].from=2026-12-09",
    "invest.market.cpi-moves[0].to=2026-12-10",
    "invest.schedule.collection-cron=-",
    "invest.digest.automatic-enabled=false",
    "invest.digest.test-enabled=true",
    "invest.digest.manual-cap=4",
    "invest.digest.research-enabled=true",
    "invest.digest.omniroute.enabled=false",
])
@Import(PostgresTestcontainer::class, DailyDigestIntegrationTest.FakePorts::class)
class DailyDigestIntegrationTest @Autowired constructor(
    private val router: CommandRouter,
    private val decisionCalls: AtomicInteger,
    private val sender: FakeSender,
    private val accounts: AccountRepository,
    private val instruments: InstrumentRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val bars: MarketBarRepository,
    private val keyRates: KeyRateRepository,
    private val dataSource: DataSource,
    private val history: ResearchHistory,
    private val feed: DigestFeed,
    private val broker: NoCallBroker,
    private val noCallMoex: NoCallMoex,
    private val noCallCbr: NoCallCbr,
) {
    class DigestFeed : NewsSource, CbrEvents, ResearchPages {
        var macroReads = 0
        private val headline = Headline(45, "Рынок акций <тест>", TEST_NOW)
        override fun interfaxIndex() = listOf(headline).also { macroReads++ }
        override fun interfaxArticle(id: Int) = InterfaxArticle(headline,
            FetchedPage(INTERFAX_BUSINESS + id, "Индекс вырос после решения Банка России сохранить ключевую ставку на уровне 16,5% годовых.", TEST_NOW)
        ).also { macroReads++ }
        override fun keyDecision() = FetchedPage(KEY_DECISION,
            "Совет директоров Банка России 8 декабря 2026 года принял решение сохранить ключевую ставку на уровне 16,50% годовых.\n" +
                "Следующее заседание Совета директоров Банка России, на котором будет рассматриваться вопрос об уровне ключевой ставки, запланировано на 12 февраля 2027 года. Время публикации пресс-релиза о решении Совета директоров Банка России и среднесрочного прогноза – 13:30 по московскому времени.",
            TEST_NOW).also { macroReads++ }
        var keyReads = 0
        override fun keyTable(): FetchedPage {
            keyReads++
            return FetchedPage(KEY_TABLE, "08.12.2026 16,50", TEST_NOW)
        }
        var moexReads = 0
        var cbrReads = 0
        var auctionReads = 0
        override fun calendarPosts(source: ru.enzolu.invest.domain.port.CalendarSource) =
            if (source == ru.enzolu.invest.domain.port.CalendarSource.ROSSTAT && moexReads > 1) {
                listOf(ru.enzolu.invest.domain.port.CalendarPost(1234, TEST_NOW,
                    "100,11% – ИПЦ с 1 по 7 декабря 2026 года Подробнее #ИПЦ_неделя"))
            } else emptyList()
        private val auction = Headline(106814,
            "О проведении 09 декабря 2026 года аукционов по размещению ОФЗ выпуска № 29030RMFS и выпуска № 29032RMFS",
            Instant.parse("2026-12-08T14:49:50Z"))
        override fun ofzAuction(expected: Headline, date: LocalDate, issues: Set<String>): OfzAuction? {
            auctionReads++
            if (expected != auction || date != TEST_DATE.plusDays(1) || issues != setOf("29030", "29032")) return null
            return OfzAuction(mapOf(
                "29030" to BidWindow(LocalTime.NOON, LocalTime.of(12, 30)),
                "29032" to BidWindow(LocalTime.of(14, 30), LocalTime.of(15, 0)),
            ))
        }

        override fun headlines(): NewsPage {
            moexReads++
            return NewsPage(listOf(Headline(123, "Фондовый рынок & <обзор>", TEST_NOW), auction), false)
        }
        override fun events(now: Instant): NewsPage {
            now shouldBe TEST_NOW
            cbrReads++
            if (cbrReads == 1) return NewsPage(listOf(Headline(321, "Обзор", TEST_NOW)), false)
            throw java.io.IOException("private RSS error")
        }
        override fun rates(source: RateSource) = null
        override fun mirror(item: Headline) = null
    }

    @TestConfiguration(proxyBeanMethods = false)
    class FakePorts {
        @Bean @Primary fun digestFeed() = DigestFeed()
        @Bean @Primary fun fakeClock(): Clock = Clock.fixed(Instant.parse("2026-12-08T16:15:00Z"), MOSCOW)
        @Bean @Primary fun fakeSender(): FakeSender = FakeSender()
        @Bean @Primary fun idleTelegramApi() = IdleTelegramApi()
        @Bean @Primary fun fakeCalendar(): TradingCalendar = TradingCalendar {
            MarketSession.Trading(Instant.parse("2026-12-08T16:00:00Z"))
        }
        @Bean @Primary fun noCallBroker(): NoCallBroker = NoCallBroker()
        @Bean @Primary fun noCallMoex(): NoCallMoex = NO_CALL_MOEX
        @Bean @Primary fun noCallCbr(): NoCallCbr = NO_CALL_CBR
        @Bean fun decisionCalls() = AtomicInteger()
        @Bean @Primary fun fakeDecision(decisionCalls: AtomicInteger): DecisionPort = DecisionPort { request ->
            val attempt = decisionCalls.incrementAndGet()
            request.rechecked shouldBe setOf(request.facts.single { it.metric == FactMetric.KEY_RATE }.id)
            request.toString() shouldNotContain "Фондовый рынок"
            request.toString() shouldNotContain "Рынок акций"
            request.toString() shouldNotContain "interfax.ru"
            request.toString() shouldNotContain "совпадают"
            request.facts.none { it.metric.localOnly } shouldBe true
            if (attempt == 3) error("private provider details")
            val factId = request.facts.single { it.metric == FactMetric.FLOW_ADJUSTED_CHANGE }.id
            Commentary.Valid(DecisionSet(
                noMaterialChange = false,
                headline = listOf(EvidenceStatement("Сохранённый факт [${factId}] проверен", listOf(factId))),
                changes = emptyList(), watch = request.facts.filter { it.metric == FactMetric.QUANTITY }.map { fact ->
                    val statement = EvidenceStatement("Наблюдаем позицию [${fact.id}]", listOf(fact.id))
                    ru.enzolu.invest.domain.digest.WatchEntry(requireNotNull(fact.instrumentRef), statement, statement, statement)
                },
                trades = request.facts.filter { it.metric == FactMetric.QUANTITY }.map { fact ->
                    val limit = request.facts.first { it.metric == FactMetric.LIMIT_EXCESS && it.instrumentRef == fact.instrumentRef }
                    val reason = EvidenceStatement("Снизить концентрацию [${fact.id}]", listOf(fact.id, limit.id))
                    val counter = EvidenceStatement("Возможен рост позиции", listOf(fact.id))
                    ru.enzolu.invest.domain.digest.TradeIdea(requireNotNull(fact.accountRef), requireNotNull(fact.instrumentRef),
                        ru.enzolu.invest.domain.policy.TradeSide.SELL, 2, BigDecimal("700"),
                        ru.enzolu.invest.domain.policy.Confidence.HIGH, TEST_DATE.plusDays(3), 90,
                        reason, null, reason, counter, EvidenceStatement("Динамика неизвестна", listOf(fact.id)),
                        ru.enzolu.invest.domain.digest.PriceLevels(BigDecimal("300"), BigDecimal("310"), BigDecimal("289.999")))
                },
            ))
        }
    }

    @Test
    @Transactional
    fun `status uses the digest trading date and reports disabled collection independently of startup sync`() {
        val account = accounts.upsert(Account(null, "synthetic-status", AccountKind.REAL, "Тест", true, BrokerAccountType.IIS))
        fun save(day: LocalDate, at: Instant) {
            snapshots.save(PortfolioSnapshot(account.id!!, day, at, rub("100"), rub("100"), emptyList()))
        }
        save(TEST_DATE.minusDays(1), TEST_NOW.minusSeconds(27 * 3600))
        router.handle("/status") shouldContain "Портфель · STALE"
        save(TEST_DATE, TEST_NOW)
        val current = router.handle("/status")
        current shouldContain "Портфель · FRESH"
        current shouldContain "Сбор по расписанию отключён"
    }

    @Test
    fun `owner digest persists exact rendered message and suppresses a replay`() {
        seedSyntheticPortfolio()

        router.handle(120L, "/digest") shouldBe null
        val delivered = sender.sent.toList()
        delivered.joinToString() shouldContain "/why 1 08.12.2026"
        router.handle("/why 1 08.12.2026") shouldContain "Наблюдаем позицию 300"
        router.handle("/why 1") shouldContain "SYNTH"
        delivered.joinToString() shouldContain "Продажа · SYNTH · по черновику политики"
        delivered.joinToString() shouldContain "2 лот."
        delivered.joinToString() shouldContain "/why 4 08.12.2026"
        val explanation = router.handle("/why 4 08.12.2026")
        explanation shouldContain "Снизить концентрацию 300"
        explanation shouldContain "MCFTR"
        explanation shouldContain "599,76 ₽"
        explanation shouldContain "300–310 ₽"
        explanation shouldContain "289,999 ₽"
        explanation shouldNotContain "Сделка не предлагалась"
        router.handle("/why 5 08.12.2026") shouldNotContain "Снизить концентрацию"
        val recommendations = ru.enzolu.invest.storage.JdbcRecommendationHistory(org.springframework.jdbc.core.simple.JdbcClient.create(dataSource))
        val issued = recommendations.latest(setOf(UID), TEST_DATE).single()
        issued.draft.trade?.lots shouldBe 2
        issued.deliveredAt shouldBe TEST_NOW
        router.handle("Какая цена SYNTH TQBR?") shouldContain "300,00 ₽"
        router.handle("А позиция по нему?") shouldContain "300 шт"
        router.handle("/deep Объясни риски портфеля") shouldContain "Разбор ИИ отключён"
        router.handle("Какие рекомендации за 7 дней?") shouldContain "SYNTH"
        router.handle("Покажи тезис SYNTH") shouldContain "Снизить концентрацию"
        router.handle("Последняя сводка") shouldContain delivered.first()
        router.handle("События на 7 дней") shouldContain "Календарь отключён"
        router.handle("Цена UNKNOWN") shouldContain "не найден"
        router.handle("Что в списке наблюдения?") shouldContain "наблюдения"
        router.handle("Облигация SYNTH") shouldContain "не облигация"
        delivered.isNotEmpty() shouldBe true
        delivered.joinToString("\n") shouldContain "100 000,00 ₽"
        delivered.joinToString("\n") shouldContain "Сохранённый факт 300,00 ₽"
        delivered.joinToString("\n") shouldContain "Финансовый результат: +300,00 ₽"
        delivered.joinToString("\n") shouldContain "Данные подтверждены."
        delivered.joinToString("\n") shouldContain "Комментарий модели"
        delivered.joinToString("\n") shouldContain "Фондовый рынок &amp; &lt;обзор&gt;"
        delivered.joinToString("\n") shouldContain "SYNTH · плановая проверка заголовков"
        history.latest(setOf(UID), TEST_DATE) shouldBe mapOf(UID to TEST_DATE)
        delivered.joinToString("\n") shouldNotContain "private RSS error"
        delivered.joinToString("\n") shouldNotContain "по акциям"
        router.handle("/help") shouldNotContain "/calendar"
        router.handle("/calendar") shouldBe "Неизвестная команда. Список команд: /help"
        router.handle(120L, "/digest") shouldBe null
        sender.sent shouldContainExactly delivered
        feed.keyReads shouldBe 1
        feed.macroReads shouldBe 3
        delivered.joinToString("\n") shouldContain "Рынок акций &lt;тест&gt;"
        delivered.joinToString("\n") shouldContain "Ставка и действие совпадают"
        delivered.joinToString("\n") shouldContain "Следующее заседание ЦБ · 12.02.2027"
        delivered.joinToString("\n") shouldContain "ИПЦ за неделю · 10.12.2026 · перенос с 09.12.2026"
        delivered.joinToString("\n") shouldContain "Аукционы ОФЗ · 09.12.2026 · объявлены · 29030 и 29032"
        delivered.joinToString("\n") shouldContain "Сбор заявок на бирже · 29030 12:00–12:30 · 29032 14:30–15:00"
        val calendar = router.handle("/news macro history")
        calendar shouldContain "09.12.2026 · объявлены · 29030 и 29032"
        calendar shouldContain "https://www.moex.com/n106814"
        feed.auctionReads shouldBe 1
        delivered.joinToString("\n") shouldContain "Ключевая ставка · совпадает"
        feed.moexReads shouldBe 1
        feed.cbrReads shouldBe 1
        broker.calls.get() shouldBe 0
        noCallMoex.calls shouldBe 0
        noCallCbr.calls shouldBe 0

        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("""
                    select status, archive ->> 'promptVersion' as prompt, archive ->> 'schemaVersion' as version,
                        jsonb_exists(archive -> 'factSheet', 'corporate') as corporate,
                        exists (select 1 from jsonb_array_elements(archive -> 'factSheet' -> 'facts') f
                          where f ->> 'metric' = 'FLOW_ADJUSTED_CHANGE' and jsonb_array_length(f -> 'inputs') = 2) as linked,
                        exists (select 1 from jsonb_array_elements(archive -> 'factSheet' -> 'facts') f
                          where f ->> 'metric' = 'INPUT_TOTAL') as baseline,
                        exists (select 1 from jsonb_array_elements(archive -> 'factSheet' -> 'facts') f
                          where f ->> 'metric' = 'LOCAL_PERIOD_PROFIT' and jsonb_array_length(f -> 'inputs') = 4) as period_profit
                    from digest_run where run_date = '$TEST_DATE'
                """.trimIndent()).use { rows ->
                    rows.next() shouldBe true
                    rows.getString("status") shouldBe "SENT"
                    rows.getString("prompt") shouldBe ru.enzolu.invest.domain.digest.DIGEST_PROMPT_VERSION
                    rows.getString("version") shouldBe "4"
                    rows.getBoolean("corporate") shouldBe false
                    rows.getBoolean("linked") shouldBe true
                    rows.getBoolean("baseline") shouldBe true
                    rows.getBoolean("period_profit") shouldBe true
                }
                statement.executeQuery("select p.status, p.message_id, p.html from digest_message_part p join digest_run r on r.id = p.run_id where r.run_date = '$TEST_DATE'").use { rows ->
                    rows.next() shouldBe true
                    Triple(rows.getString("status"), rows.getLong("message_id"), rows.getString("html")) shouldBe
                        Triple("SENT", 721L, delivered.single())
                }
            }
        }

        router.callback("120", "n1:digest")!!.invoke() shouldBe null
        router.callback("120", "n1:digest")!!.invoke() shouldBe null
        sender.sent.size shouldBe 2
        sender.sent.last() shouldNotContain "плановая проверка заголовков"
        sender.sent.last() shouldContain "Лента Банка России недоступна"
        sender.sent.last() shouldNotContain "private RSS error"
        decisionCalls.get() shouldBe 2
        val readsBeforeRepeat = feed.moexReads
        val logger = LoggerFactory.getLogger(DigestRunner::class.java) as Logger
        val events = ListAppender<ILoggingEvent>()
        events.start()
        logger.addAppender(events)
        try {
            router.message(121, "📰 Сводка") shouldBe null
        } finally {
            logger.detachAppender(events)
            events.stop()
        }
        feed.moexReads shouldBe readsBeforeRepeat
        val diagnostic = events.list.single { it.level == Level.WARN }
        diagnostic.throwableProxy shouldBe null
        diagnostic.formattedMessage.matches(Regex("Digest commentary unavailable: reason=PROVIDER_FAILED elapsedMs=[0-9]+")) shouldBe true
        sender.sent.last() shouldNotContain "private provider details"
        recommendations.latest(setOf(UID), TEST_DATE).single() shouldBe issued
        router.handle(122L, "/digest test") shouldBe null
        router.handle(122L, "/digest test") shouldBe null
        sender.sent.last() shouldContain "Тестовая сводка"
        sender.sent.last() shouldContain "ИПЦ 100,11%"
        router.handle("/news macro history") shouldBe calendar
        sender.sent.last() shouldContain "Комментарий модели отключён."
        router.callback("121", "n1:digest")!!.invoke()!!.html shouldContain "Лимит"
        sender.sent.size shouldBe 4
        decisionCalls.get() shouldBe 3
        sender.finalParts shouldBe listOf(true, true, true, true)
        router.handle("Какие новости по SYNTH?") shouldContain "SYNTH"
        broker.calls.get() shouldBe 0
    }

    private fun seedSyntheticPortfolio() {
        val account = accounts.upsert(Account(null, "digest-test-${System.identityHashCode(this)}", AccountKind.REAL,
            "Тестовый счёт", true, BrokerAccountType.BROKERAGE))
        instruments.upsert(Instrument(
            uid = UID, figi = "test-figi", ticker = "SYNTH", classCode = "TQBR", isin = null,
            type = InstrumentType.SHARE, name = "Синтетическая акция", sector = null, lot = 1,
            currency = CurrencyCode.RUB, nominal = null, flags = emptySet(), emitterId = null,
            updatedAt = TEST_NOW,
        ))
        snapshots.save(PortfolioSnapshot(
            accountId = account.id!!, tradingDate = TEST_DATE.minusDays(1), takenAt = TEST_NOW.minusSeconds(86400),
            totalValue = rub("99700"), cash = rub("10000"),
            positions = listOf(Position(UID, BigDecimal("300"), rub("89700"), rub("299"), rub("280"), null, null)),
        ))
        snapshots.save(PortfolioSnapshot(
            accountId = account.id!!, tradingDate = TEST_DATE, takenAt = TEST_NOW, operationsSynced = true,
            totalValue = rub("100000"), cash = rub("10000"),
            positions = listOf(Position(UID, BigDecimal("300"), rub("90000"), rub("300"), rub("280"), null, null)),
        ))
        bars.saveAll(listOf(
            DailyBar("SYNTH", "TQBR", TEST_DATE, BigDecimal("300"), QuoteUnit.CURRENCY, BigDecimal("1000000")),
            DailyBar("IMOEX", "SNDX", TEST_DATE, BigDecimal("2800"), QuoteUnit.POINTS, null),
            DailyBar("RGBI", "SNDX", TEST_DATE, BigDecimal("110"), QuoteUnit.POINTS, null),
            DailyBar("RGBITR", "SNDX", TEST_DATE, BigDecimal("700"), QuoteUnit.POINTS, null),
            DailyBar("MCFTR", "RTSI", TEST_DATE, BigDecimal("4000"), QuoteUnit.POINTS, null),
        ))
        keyRates.saveAll(listOf(KeyRate(TEST_DATE, BigDecimal("16.5"))))
    }

    companion object {
        private val UID = InstrumentUid("synthetic-digest-instrument")
        val TEST_DATE = LocalDate.parse("2026-12-08")
        private val TEST_NOW = Instant.parse("2026-12-08T16:15:00Z")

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

        private val NO_CALL_MOEX = NoCallMoex()
        private val NO_CALL_CBR = NoCallCbr()
        private fun rub(value: String) = Money.of(value, CurrencyCode.RUB)
    }

    class FakeSender : DigestSender {
        override val destination: String = "a".repeat(64)
        val sent = mutableListOf<String>()
        val finalParts = mutableListOf<Boolean>()
        override fun send(html: String, finalPart: Boolean): SendOutcome {
            finalParts += finalPart
            sent += html
            return SendOutcome.Accepted(721L)
        }
    }

    class NoCallMoex : MoexPort {
        var calls = 0
        private fun unexpected(): Nothing { calls++; throw AssertionError("test must not call MOEX") }
        override fun history(market: ru.enzolu.invest.domain.market.MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> = unexpected()
        override fun gCurve(date: LocalDate): List<ru.enzolu.invest.domain.market.GCurvePoint> = unexpected()
        override fun bondSchedule(secid: String): ru.enzolu.invest.domain.market.BondSchedule = unexpected()
        override fun securityInfo(secid: String): ru.enzolu.invest.domain.market.SecurityInfo? = unexpected()
    }

    class NoCallCbr : CbrPort {
        var calls = 0
        private fun unexpected(): Nothing { calls++; throw AssertionError("test must not call CBR") }
        override fun fxRates(date: LocalDate): List<ru.enzolu.invest.domain.market.OfficialFx> = unexpected()
        override fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> = unexpected()
    }

    class NoCallBroker : BrokerPort {
        val calls = AtomicInteger()
        private fun unexpected(): Nothing { calls.incrementAndGet(); throw AssertionError("test must not call broker") }
        override fun accounts(): List<BrokerAccount> = unexpected()
        override fun portfolio(account: Account): PortfolioSnapshot = unexpected()
        override fun operations(account: Account, from: Instant, to: Instant) = unexpected()
        override fun instrument(uid: InstrumentUid): Instrument? = unexpected()
        override fun findInstrument(ticker: String): Instrument? = unexpected()
        override fun lastPrice(uid: InstrumentUid) = unexpected()
    }

    class IdleTelegramApi : TelegramApi {
        override fun getUpdates(offset: Long?, timeoutSeconds: Int): List<Update> {
            // No updates or network I/O; the poller's close interrupts the long poll.
            CountDownLatch(1).await()
            return emptyList()
        }

        override fun setMyCommands(chatId: Long, commands: List<BotCommand>) = Unit
        override fun answerCallbackQuery(id: String, text: String?): Unit = error("Unexpected callback")
        override fun sendMessage(chatId: Long, html: String, markup: Markup?): Long = throw AssertionError("unexpected Telegram reply")
        override fun editMessage(chatId: Long, messageId: Long, html: String, markup: Markup.Inline?): Unit = error("Unexpected edit")
        override fun removeButtons(chatId: Long, messageId: Long): Unit = error("Unexpected cleanup")
    }
}
