package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckResult
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.telegram.api.Markup
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.render.MarketRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.digest.DeliveryFailure
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.digest.run.RunReply

class CommandRouterTest {

    private var liveCalls = 0
    private var live: () -> List<AccountSync> = { liveCalls++; emptyList() }
    private val plain = PortfolioRenderer()
    private val portfolio = PortfolioCommand(
        live = { live() },
        stored = { emptyList() },
        analyze = { error("no accounts, nothing to analyze") },
        report = PortfolioReport(plain),
        plain = plain,
    )
    private val emptyMarket = MarketSnapshot(
        takenAt = Instant.parse("2026-10-31T09:00:00Z"),
        indices = MarketDataSync.INDICES.map { IndexQuote(it, null, Freshness.NO_DATA) },
        keyRate = null, fx = emptyList(), curveDate = null, curve = emptyList(),
    )
    private val check = CheckCommand({ CheckResult.Rejected("test rejection") }, CheckRenderer())
    private val router = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check)

    @Test
    fun `keyboard labels and menu work without optional handlers`() {
        router.handle("📊 Рынок") shouldBe router.handle("/market")
        router.handle("/menu") shouldContain "/hide"
        router.handle("/check") shouldContain "операцию"
    }

    @Test
    fun `help lists active commands and start opens the persistent keyboard`() {
        val help = router.message(1, "/help")!!
        help.markup shouldBe null
        help.html shouldContain "/check &lt;buy|sell|купить|продать&gt;"
        help.html shouldContain "/portfolio"
        help.html shouldContain "/market"
        val menu = router.message(2, "/menu")!!
        router.message(3, "/start") shouldBe menu
        (menu.markup as Markup.Keyboard).rows shouldBe listOf(listOf("💼 Портфель", "📊 Рынок"), listOf("🧮 Проверка", "⚙️ Меню"))
        router.message(4, "/hide")!!.markup shouldBe Markup.Remove
        router.commands.map { it.command } shouldBe listOf("portfolio", "market", "check", "menu", "help", "hide", "cancel")
        router.callback("a", "n1:income") shouldBe null
        router.callback("a", "n1:digest") shouldBe null
        router.callback("a", "/portfolio") shouldBe null
        liveCalls shouldBe 0
    }

    @Test
    fun `related buttons launch only available actions and discard the previous draft`() {
        val full = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            DigestCommand("dest") { RunReply.Delivered }, CorporateCommand { it.name })
        val rows = (full.message(1, "💼 Портфель")!!.markup as Markup.Inline).rows
        rows.flatten().map { it.data } shouldBe listOf("n1:income", "n1:dividends", "n1:calendar", "n1:digest")
        val old = (full.message(2, "🧮 Проверка")!!.markup as Markup.Inline).rows.first().first().data
        full.callback("1", "n1:income")!!.invoke()!!.html shouldBe "INCOME"
        full.callback("2", old) shouldBe null
        full.message(3, "/check")
        full.handle("/cancel") shouldContain "отменена"
        full.handle("5") shouldContain "/help"
        full.handle("/check")
        full.handle("/market")
        full.handle("5") shouldContain "/help"
    }

    @Test
    fun `callback keys are stable but disjoint from message keys`() {
        val keys = mutableListOf<String>()
        val full = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            DigestCommand("dest") { keys += it; RunReply.Delivered })
        full.message(42, "📰 Сводка") shouldBe null
        for (id in listOf("42", "42", "43")) full.callback(id, "n1:digest")!!.invoke() shouldBe null
        keys.size shouldBe 4
        keys.first() shouldBe "2bc8f87ed68421f1a58459241f85df0c258d1ed171dc769fbc02fc950fc4d863"
        keys[1] shouldBe keys[2]
        keys.distinct().size shouldBe 3
    }

    @Test
    fun `all enabled combinations expose consistent keyboard commands help and working report links`() {
        for (digest in listOf(false, true)) for (corporate in listOf(false, true)) {
            val instance = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
                if (digest) DigestCommand("dest") { RunReply.Delivered } else null,
                if (corporate) CorporateCommand { it.name } else null)
            val reports = buildList {
                addAll(listOf("portfolio", "market"))
                if (digest) add("digest")
                if (corporate) addAll(listOf("calendar", "income", "dividends"))
            }
            val commands = reports + listOf("check", "menu", "help", "hide", "cancel")
            instance.commands.map { it.command } shouldBe commands
            val help = instance.handle("/help")
            commands.forEach { help shouldContain "/$it" }
            val rows = (instance.message(1, "/menu")!!.markup as Markup.Keyboard).rows
            rows.all { it.size in 1..2 } shouldBe true
            val labels = rows.flatten()
            labels.size shouldBe reports.size + 2
            reports.zip(labels).forEach { (name, label) ->
                val report = instance.message(2, label)
                report shouldBe instance.message(2, "/$name")
                val markup = if (name == "digest") Navigation(digest, corporate).digestButtons()
                    else report!!.markup as Markup.Inline
                markup.rows.isNotEmpty() shouldBe true
                markup.rows.flatten().forEach { button ->
                    val target = button.data.removePrefix("n1:")
                    (target in commands) shouldBe true
                    instance.callback("3", button.data)!!.invoke() shouldBe instance.message(3, "/$target")
                }
            }
        }
    }

    @Test
    fun `non-private mode keeps only old commands and no shared state`() {
        router.message(1, "/check", false)!!.html shouldContain "Использование"
        router.message(2, "/market", false)!!.markup shouldBe null
        router.message(3, "💼 Портфель", false)!!.html shouldContain "/help"
        router.message(4, "/help", false)!!.html shouldNotContain "/menu"
        liveCalls shouldBe 0
    }

    @Test
    fun `check command passes arguments including Telegram bot suffix`() {
        router.handle("/check@enzolu_invest_bot buy SBER 1") shouldBe
            "<b>Проверка плана</b>\n⚠️ test rejection"
        router.handle("/check") shouldContain "операцию"
    }

    @Test
    fun `portfolio syncs live`() {
        router.handle("/portfolio") shouldBe "<b>Портфель</b>\nСчетов нет."
        liveCalls shouldBe 1
    }

    @Test
    fun `command with bot suffix and arguments is recognised`() {
        router.handle("/portfolio@enzolu_invest_bot now") shouldStartWith "<b>Портфель</b>"
        router.handle("/market@enzolu_invest_bot") shouldStartWith "<b>Рынок</b>"
    }

    @Test
    fun `portfolio falls back to the stored snapshot with the reason`() {
        live = { throw BrokerException("T-Invest UNAVAILABLE: <down>") }

        router.handle("/portfolio") shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.
            Счетов нет.

            Причина: T-Invest UNAVAILABLE: &lt;down&gt;
        """.trimIndent()
    }

    @Test
    fun `portfolio falls back on any live sync failure but keeps internal messages out of the chat`() {
        live = { throw IllegalArgumentException("Unknown currency code: xau") }

        val reply = router.handle("/portfolio")

        reply shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.
            Счетов нет.

            Причина: внутренняя ошибка, подробности в логах.
        """.trimIndent()
        reply shouldNotContain "xau"
    }

    @Test
    fun `market renders the stored overview`() {
        val reply = router.handle("/market")

        reply shouldStartWith "<b>Рынок</b> · 31.10.2026 12:00 МСК"
        reply shouldContain "Кривая ОФЗ: нет данных"
    }

    @Test
    fun `a failed market read propagates to the poller`() {
        val failing = CommandRouter(portfolio, MarketCommand({ error("market store is down") }, MarketRenderer()), check)

        shouldThrow<IllegalStateException> { failing.handle("/market") }
    }

    @Test
    fun `digest command accepts Telegram suffix and rejects arguments`() {
        var received: String? = null
        val digest = DigestCommand("dest") { key -> received = key; RunReply.Delivered }
        val withDigest = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, digest)

        withDigest.handle(42, "/digest@enzolu_invest_bot") shouldBe null
        received shouldBe "2bc8f87ed68421f1a58459241f85df0c258d1ed171dc769fbc02fc950fc4d863"
        withDigest.handle(43, "/digest invalid") shouldBe "Использование: /digest"
        withDigest.handle("/digest") shouldBe "Запустите /digest сообщением в Telegram"
        withDigest.handle(44, "/help") shouldContain "/digest"
        router.handle("/help") shouldNotContain "/digest"
    }

    @Test
    fun `digest command reports waiting unknown and destination failure safely`() {
        val replies = listOf(
            RunReply.Busy to "Сводка уже собирается",
            RunReply.ManualCap to "Лимит ручных сводок на сегодня исчерпан",
            RunReply.InternalFailure to "Не удалось выполнить команду: внутренняя ошибка, подробности в логах.",
            RunReply.Waiting to "Сводка подготовлена. Отправка отложена",
            RunReply.DeliveryUnknown(java.time.LocalDate.parse("2026-12-08")) to "Не удалось подтвердить отправку сводки за 08.12.2026. Повторной отправки не будет",
            RunReply.DeliveryFailed(java.time.LocalDate.parse("2026-12-08"), DeliveryFailure.REJECTED) to "Сводка за 08.12.2026 не доставлена",
            RunReply.DeliveryFailed(java.time.LocalDate.parse("2026-12-08"), DeliveryFailure.DESTINATION_CHANGED) to "Сводка за 08.12.2026 не доставлена. Настройки получателя изменились",
        )
        replies.forEach { (reply, expected) ->
            CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
                DigestCommand("destination") { reply }).handle(42, "/digest") shouldBe expected
        }
    }

    @Test
    fun `corporate pages route only when enabled and reject arguments before reading`() {
        var pagesRead = 0
        val router = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand { pagesRead++; it.name },
        )

        router.handle("/calendar@investbot") shouldBe "CALENDAR"
        router.handle("/income") shouldBe "INCOME"
        router.handle("/dividends") shouldBe "DIVIDENDS"
        router.handle("/income 2024") shouldBe "Команда /income не принимает аргументы."
        router.handle("/income@investbot\t2024") shouldBe "Команда /income не принимает аргументы."
        router.handle("/check\tbuy") shouldBe "Неизвестная команда. Список команд: /help"
        router.handle("/help").contains("/calendar") shouldBe true
        router.handle("/help") shouldContain "/income"
        router.handle("/help") shouldContain "/dividends"
        pagesRead shouldBe 3
    }

    @Test
    fun `unknown command and free text get fixed replies`() {
        router.handle("/digest") shouldBe "Неизвестная команда. Список команд: /help"
        for (command in listOf("/calendar", "/dividends", "/income")) {
            router.handle(command) shouldBe "Неизвестная команда. Список команд: /help"
        }
        router.handle("Как дела у Сбера?") shouldBe
            "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
