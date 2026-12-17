package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.WatchCommand
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.analysis.PriceMove
import ru.enzolu.invest.digest.analysis.PriceScan
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class ResearchCommandTest {
    private val now = Instant.parse("2026-12-01T22:00:00Z")
    private val share = Instrument(InstrumentUid("one"), "f", "SBER", "TQBR", "RU0009029540",
        InstrumentType.SHARE, "<bank>", null, 10, CurrencyCode.RUB, null, emptySet(), null, now)
    private val rub = Money.of("100", CurrencyCode.RUB)
    private fun account(i: Instrument) = AccountSync(
        Account(1, "secret", AccountKind.REAL, "A&B", true),
        PortfolioSnapshot(1, LocalDate.parse("2026-12-02"), now, rub, rub,
            listOf(Position(i.uid, "2".toBigDecimal(), rub, null, null, null, null))),
        ConsistencyReport(emptyList(), true), mapOf(i.uid to i), 0,
    )

    private fun detail(quote: String, accounts: List<AccountSync> = listOf(account(share)), watch: WatchCommand? = null): String {
        val source = object : NewsSource {
            override fun headlines() = error("no extra requests")
            override fun article(expected: Headline) = Publication(quote, now)
        }
        return ResearchCommand({ accounts }, watch, source = source).detail(Headline(1, "Объявление", now))
    }

    private fun restriction(day: String, code: String = "SBER") =
        "Для ценной бумаги $code Банк с торгового дня $day в ходе Основной торговой сессии применяется следующее ограничение: +10%."

    @Test
    fun `moves promote same session headlines without assigning causality or promoting old mentions`() {
        val end = LocalDate.parse("2026-12-01")
        val scan = PriceScan(end, 1, 1, listOf(PriceMove(share.uid, "SBER", "TQBR", Ratio("0.04".toBigDecimal()))))
        val command = ResearchCommand({ listOf(account(share)) }, moves = { _, _ -> scan }) {
            NewsPage(listOf(Headline(1, "SBER", now), Headline(2, "SBER", now.minusSeconds(86400)),
                Headline(3, "SBER", now.minusSeconds(6 * 86400))), false)
        }
        val report = command.report()
        report.items.map { it.id } shouldBe listOf(2, 1, 3)
        report.html shouldContain "01.12.2026"
        report.html shouldContain "+4,00 %"
        report.html.split("За день движения").size shouldBe 2
        report.html shouldContain "Причина движения не установлена"
    }

    @Test
    fun `failed local scan keeps both feeds available without exposing exceptions`() {
        val events = CbrEvents { NewsPage(listOf(Headline(1, "Обзор", now)), false) }
        val command = ResearchCommand({ listOf(account(share)) }, cbr = events, moves = { _, _ -> error("private") }) {
            NewsPage(listOf(Headline(2, "SBER", now)), false)
        }
        val report = command.report()
        report.html shouldContain "Не удалось проверить движения цен"
        report.html shouldContain "Обзор"
        report.html shouldNotContain "private"
        report.items.single().id shouldBe 2
    }

    @Test
    fun `issuer name matches use stored MOEX ids and CBR stays readable during MOEX outage`() {
        val events = CbrEvents {
            NewsPage(listOf(Headline(1, "Сбербанк-АСТ", now), Headline(2, "Обзор", now),
                Headline(3, "Сбербанк & <проект>", now.minusSeconds(1))), false)
        }
        val command = ResearchCommand({ listOf(account(share)) }, cbr = events, issuers = { mapOf("SBER" to "484") }) {
            error("secret")
        }
        val report = command.report()
        report.items shouldBe emptyList()
        report.html shouldContain "Мосбиржи недоступна"
        report.html shouldContain "Банк России"
        report.html shouldContain "https://www.cbr.ru/press/event/?id=3"
        report.html shouldContain "Сбербанк &amp; &lt;проект&gt;"
        report.html shouldContain "По названию · SBER"
        report.html shouldNotContain "secret"
        report.html shouldNotContain "Выберите номер"
        report.html.split("По названию").size shouldBe 2
    }

    @Test
    fun `CBR failure preserves MOEX numbering and ticker by itself does not prove issuer name`() {
        val command = ResearchCommand({ listOf(account(share)) }, cbr = CbrEvents { error("secret") }) {
            NewsPage(listOf(Headline(1, "Сбербанк", now), Headline(2, "SBER", now)), false)
        }
        val report = command.report()
        report.items.map { it.id } shouldBe listOf(2, 1)
        report.html shouldContain "Лента Банка России недоступна"
        report.html shouldNotContain "По названию"
        report.html shouldNotContain "secret"
    }

    @Test
    fun `MOEX mirror comparison distinguishes identical evidence missing mirror and conflict`() {
        val item = Headline(123, "Тема", now)
        val quote = restriction("02.12.2026").replace("+10%.", "+10% от расчетной цены.")
        var web: String? = quote
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = web?.let { FetchedPage("https://www.moex.com/n123", it, now) }
        }
        val source = object : NewsSource {
            override fun headlines() = error("unused")
            override fun article(expected: Headline) = Publication(quote, now)
        }
        val command = ResearchCommand({ emptyList() }, pages = pages, source = source,
            clock = java.time.Clock.fixed(now, java.time.ZoneOffset.UTC))
        command.detail(item) shouldContain "Цитата совпадает"
        command.detail(item) shouldContain "Числовое доказательство: подтверждено"
        web = quote.replace("+10%", "+15%")
        val conflict = command.detail(item)
        conflict shouldContain "Расхождение"
        conflict shouldContain "+15%"
        conflict shouldNotContain "Лимит основной сессии"
        conflict shouldContain "Числовое доказательство: спорное"
        for (different in listOf(quote.replace("SBER", "GAZP"), quote.replace("02.12", "03.12"),
            quote.replace("от расчетной цены", "от другой цены"), "Доходность 12%.")) {
            web = different
            val unrelated = command.detail(item)
            unrelated shouldContain "Расхождение"
            unrelated shouldNotContain "Числовое доказательство: подтверждено"
            unrelated shouldNotContain "Числовое доказательство: спорное"
        }
        web = null
        command.detail(item) shouldContain "Сверено только с ISS"
    }

    @Test
    fun `restriction limit requires one explicit signed percentage with its reference price`() {
        val prefix = restriction("02.12.2026").substringBefore("+10%")
        val label = "Лимит основной сессии"
        detail(prefix + "+10% от расчетной цены. Подробнее") shouldContain "$label +10% от расчётной цены"
        detail(prefix + "+7,5 % от расчётной цены.") shouldContain "$label +7,5% от расчётной цены"
        for (tail in listOf("+10%.", "10% от расчетной цены.", "+10% от цены закрытия.",
            "+10% от расчетной цены. +5% от расчетной цены.", "+0% от расчетной цены.", "+10% от расчетной цен")) {
            detail(prefix + tail) shouldNotContain label
        }
    }

    @Test
    fun `listing decision date is distinct from the first scheduled trading date`() {
        val quote = "В соответствии с Правилами листинга ПАО Московская Биржа Председателем Правления " +
            "01.12.2026 приняты следующие решения: 1. Определить: 03.12.2026 как дату начала торгов " +
            "в процессе обращения следующих ценных бумаг Наименование ценной бумаги облигации"
        val text = detail(quote)
        text shouldContain "Начало торгов в процессе обращения"
        text shouldContain "Дата решения 01.12.2026"
        text shouldContain "Дата начала 03.12.2026 · впереди"
        text shouldNotContain "В портфеле ·"
        for (invalid in listOf(quote.replace("01.12", "31.11"), quote.replace("03.12", "30.11"),
            quote.replace("Определить", "Не определять"), quote + " 04.12.2026")) {
            detail(invalid) shouldContain "Дата события не установлена"
        }
    }

    @Test
    fun `verified trading restrictions distinguish old effective dates from new publication and match exact holdings`() {
        val text = detail(restriction("28.11.2026"))
        text shouldContain "Ограничение торгов"
        text shouldContain "Дата начала 28.11.2026"
        text shouldContain "ранее трёхдневного окна"
        text shouldContain "В портфеле · SBER"
        text shouldNotContain "secret"
        detail(restriction("02.12.2026", "RU0009029540")) shouldContain "В портфеле · SBER"
        detail(restriction("02.12.2026", "SBERP")) shouldNotContain "В портфеле ·"
        val duplicate = account(share.copy(uid = InstrumentUid("another")))
        detail(restriction("02.12.2026"), listOf(account(share), duplicate)) shouldContain "Код неоднозначен"
    }

    @Test
    fun `event dates require known affirmative wording and unambiguous valid evidence`() {
        val text = detail("18 декабря 2026 года Московская биржа начинает расчет и публикацию новой группы индексов.")
        text shouldContain "Начало расчёта индексов"
        text shouldContain "Дата начала 18.12.2026 · впереди"
        detail("С 02.12.2026 решением НКО НКЦ (АО) устанавливаются следующие риск-параметры на Фондовом рынке:") shouldContain
            "Дата начала 02.12.2026 · сегодня"
        for (quote in listOf(restriction("31.11.2026"), restriction("02.12.2026") + " До 03.12.2026.",
            restriction("02.12.2026").replace("применяется", "не применяется"), "Опубликовано 02.12.2026.")) {
            detail(quote) shouldContain "Дата события не установлена"
        }
    }

    @Test
    fun `watch changes require explicit lookup while ideas and headlines work offline from broker`() {
        val items = mutableMapOf<InstrumentUid, Watched>()
        val store = object : Watchlist {
            override fun entries() = items.values.toList()
            override fun add(item: Watched) = items.putIfAbsent(item.uid, item) == null
            override fun remove(uid: InstrumentUid) = items.remove(uid) != null
        }
        var requests = 0
        val watch = WatchCommand(store) { ticker, board ->
            requests++
            share.takeIf { ticker == "SBER" && board == "TQBR" }
        }
        watch.watch("SBER") shouldContain "Уточните"
        watch.watch("sber tqbr") shouldContain "Добавлено"
        watch.ideas() shouldContain "SBER"
        val command = ResearchCommand({ emptyList() }, watch) {
            NewsPage(listOf(Headline(1, "SBER", now)), false)
        }
        command.news().substringBefore("Другие") shouldContain "SBER"
        detail(restriction("02.12.2026"), emptyList(), watch) shouldContain "В наблюдении · SBER"
        watch.unwatch("SBER") shouldContain "Убрано"
        watch.ideas() shouldContain "пуст"
        requests shouldBe 2
    }

    @Test
    fun `natural position questions accept common russian wording and surrounding whitespace`() {
        val command = ResearchCommand({ listOf(account(share)) }, source = object : NewsSource {
            override fun headlines() = error("unused")
            override fun article(expected: Headline) = error("unused")
        })

        command.question("  Какая моя позиция по SBER?  ") shouldContain "<b>SBER · TQBR</b>"
        command.question("Какая у меня позиция по SBER?") shouldContain "<b>SBER · TQBR</b>"
        command.question("Сколько бумаг у меня SBER?") shouldContain "<b>SBER · TQBR</b>"
        command.question("Покажи мою позицию SBER") shouldContain "<b>SBER · TQBR</b>"
        command.question("Какая моя позиция по SBER TQBR?") shouldContain "<b>SBER · TQBR</b>"
    }

    @Test
    fun `news ranks exact tokens and escapes titles with fixed article links`() {
        val command = ResearchCommand({ listOf(account(share)) }) {
            NewsPage(listOf(Headline(1, "SBERP", now), Headline(2, "<SBER> &", now),
                Headline(3, "RU0009029540", now), Headline(4, "SBER.TEST", now)), true)
        }
        val text = command.news()
        text.substringBefore("Другие") shouldNotContain "SBERP"
        text.substringBefore("Другие") shouldContain "RU0009029540"
        text.substringBefore("Другие") shouldNotContain "SBER.TEST"
        text shouldContain "https://www.moex.com/n2"
        text shouldContain "&lt;SBER&gt; &amp;"
        text shouldContain "02.12.2026 01:00"
        text shouldContain "часть"
    }

    @Test
    fun `position answers stay per account and reject ambiguity without requesting news`() {
        val command = ResearchCommand({ listOf(account(share)) }) { error("secret") }
        val text = command.position("sber")
        text shouldContain "A&amp;B"
        text shouldContain "&lt;bank&gt;"
        text shouldContain "2 шт"
        text shouldNotContain "secret"
        command.news() shouldNotContain "secret"
        command.question("Сколько у меня SBER?") shouldBe text
        command.question("купи SBER") shouldBe null
        val other = share.copy(uid = InstrumentUid("two"), classCode = "OTHER")
        val ambiguous = ResearchCommand({ listOf(account(share), account(other)) }) { error("unexpected") }
        ambiguous.position("SBER") shouldContain "неоднозначен"
        ambiguous.position("SBER OTHER") shouldContain "2 шт"
    }
}
