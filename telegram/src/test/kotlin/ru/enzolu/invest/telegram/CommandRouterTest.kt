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
    fun `help includes check after market`() {
        router.handle("/help") shouldBe """
            <b>Команды</b>
            /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
            /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
            /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена] — проверить план без выставления заявки
            /help — эта справка
        """.trimIndent()
        router.handle("/start") shouldBe router.handle("/help")
    }

    @Test
    fun `check command passes arguments including Telegram bot suffix`() {
        router.handle("/check@enzolu_invest_bot buy SBER 1") shouldBe
            "<b>Проверка плана</b>\n⚠️ test rejection"
        router.handle("/check") shouldBe
            "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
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
        withDigest.handle(44, "/help") shouldContain "/digest — получить сводку"
        router.handle("/help") shouldNotContain "/digest — получить сводку"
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
