package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import ru.enzolu.invest.digest.check.CheckService
import java.nio.file.Path
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.telegram.CommandRouter
import ru.enzolu.invest.telegram.TelegramPoller
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.PolyusYear
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.time.MOSCOW

/** Telegram beans are created when enabled; the poller targets a closed port and just backs off. */
@SpringBootTest(
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.bot-token=123456:test-token",
        "invest.telegram.chat-id=1001",
        "invest.telegram.base-url=http://127.0.0.1:9",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
        "invest.digest.automatic-enabled=false",
        "invest.digest.omniroute.enabled=false",
    ],
)
@Import(PostgresTestcontainer::class, TelegramWiringTest.OptionalDigestPorts::class)
class TelegramWiringTest @Autowired constructor(private val context: ApplicationContext) {

    @Test
    fun `cost works offline only in private chat and starts with an empty ledger`() {
        val router = context.getBean(CommandRouter::class.java)
        router.message(1, "/cost", false)!!.html shouldContain "Неизвестная команда"
        router.handle("/cost") shouldContain "0 из 80"
        router.handle("/help") shouldContain "/cost"
        router.handle("/cost extra") shouldContain "Использование"
    }

    @TestConfiguration(proxyBeanMethods = false)
    class OptionalDigestPorts {
        @Bean @Primary fun fakeCalendar(): TradingCalendar = TradingCalendar { MarketSession.Unknown }
        @Bean @Primary fun fakeFundamentals() = TestFundamentals()
        @Bean @Primary fun fakeResearch() = TestPages()
        @Bean @Primary fun fakeSender(): FakeSender = FakeSender()
    }

    class TestFundamentals : FundamentalsSource {
        var requests = 0
        override fun load(uids: Set<InstrumentUid>): Map<InstrumentUid, AssetFigures> {
            requests++
            return uids.associateWith { AssetFigures("test", mapOf(Ttm.PROFIT to Money.of("1", CurrencyCode.RUB)), null) }
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    fun `weekly broker snapshots require private command or acknowledged button and reuse storage`() {
        val router = context.getBean(CommandRouter::class.java)
        val source = context.getBean(TestFundamentals::class.java)
        context.getBean(Watchlist::class.java).add(Watched(InstrumentUid("test-share"), "TEST", "TQBR", null))
        router.message(1, "/news fundamentals", false)!!.html shouldContain "Неизвестная команда"
        router.handle("/help") shouldContain "/news fundamentals"
        val open = requireNotNull(router.callback("query", "news:fundamentals"))
        source.requests shouldBe 0
        val html = open()!!.html
        html shouldContain "TEST"
        router.handle("/news fundamentals") shouldBe html
        source.requests shouldBe 1
    }

    @Test
    fun `private share screen with no snapshot never contacts market or reports a need`() {
        val router = context.getBean(CommandRouter::class.java)
        router.message(1, "/ideas screen", false)!!.html shouldContain "Неизвестная команда"
        router.message(2, "/ideas ai", false)!!.html shouldContain "Неизвестная команда"
        router.handle("/ideas ai") shouldBe "ИИ для идей выключен. Локальный разбор доступен в /ideas."
        router.handle("/ideas ai SBER") shouldContain "/ideas ai"
        router.handle("/ideas") shouldContain "/ideas screen"
        router.handle("/ideas screen") shouldContain "сним"
        router.handle("/ideas") shouldContain "Список наблюдения"
    }

    class TestPages : ResearchPages {
        var requests = 0
        override fun rates(source: RateSource) = null
        override fun mirror(item: Headline) = null
        override fun polyusFigures(): List<PolyusYear> {
            requests++
            return (2023..2025).map {
                PolyusYear(it, Money.of("1000000", CurrencyCode.USD), 100,
                    Money.of(if (it == 2025) "120" else "100", CurrencyCode.USD))
            }
        }
    }

    @Test
    fun `weekly financials are private deferred and reuse the database snapshot`() {
        val router = context.getBean(CommandRouter::class.java)
        val pages = context.getBean(TestPages::class.java)
        router.message(1, "/news changes", false)!!.html shouldContain "Неизвестная команда"
        router.handle("/help") shouldContain "/news changes"
        val open = requireNotNull(router.callback("query", "news:changes"))
        pages.requests shouldBe 0
        val html = open()!!.html
        html shouldContain "PLZL"
        html shouldContain "Затраты на унцию 100 $ → 120 $"
        router.handle("/news changes") shouldBe html
        pages.requests shouldBe 1
    }

    class FakeSender : DigestSender {
        override val destination = "b".repeat(64)
        val sent = mutableListOf<String>()
        override fun send(html: String, finalPart: Boolean): SendOutcome {
            sent += html
            return SendOutcome.Accepted(1)
        }
    }

    @Test
    fun `digest runner exists without model and command stays deterministic`() {
        context.getBean(DigestRunner::class.java) shouldNotBe null
        context.getBeanProvider(DecisionPort::class.java).ifAvailable shouldBe null
        val reply = context.getBean(CommandRouter::class.java).handle(121L, "/digest")
        reply shouldBe null
        context.getBean(FakeSender::class.java).sent.single().let { html ->
            html shouldContain "Данные портфеля недоступны."
            html shouldContain "Комментарий модели отключён."
            html.contains("Нет текущих позиций для комментария") shouldBe false
        }
    }

    @Test
    fun `telegram poller is wired and started`() {
        context.getBean(TelegramPoller::class.java) shouldNotBe null
    }

    /** `/market` reads only stored data (empty here), so the routed command runs without any network call. */
    @Test
    fun `market command is routed to the stored market overview`() {
        context.getBean(CommandRouter::class.java).handle("/market") shouldStartWith "<b>Рынок</b>"
    }

    companion object {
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

    @Test
    fun `check service is wired and invalid command does not sync broker`() {
        context.getBean(CheckService::class.java) shouldNotBe null
        val router = context.getBean(CommandRouter::class.java)
        router.message(100L, "/check")!!.markup shouldNotBe null
        router.handle("/check invalid") shouldBe
            "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }
}
