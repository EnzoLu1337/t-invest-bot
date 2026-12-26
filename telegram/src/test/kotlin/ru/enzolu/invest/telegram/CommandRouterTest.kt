package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckResult
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.telegram.api.Markup
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.render.IncomeDetailButton
import ru.enzolu.invest.digest.render.IncomePage
import ru.enzolu.invest.digest.render.IncomeText
import ru.enzolu.invest.digest.render.MarketRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.digest.DeliveryFailure
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.MagnitYear
import ru.enzolu.invest.domain.port.PolyusYear
import ru.enzolu.invest.domain.port.RusHydroYear
import ru.enzolu.invest.domain.port.GroupResults
import ru.enzolu.invest.domain.port.YandexFigures
import ru.enzolu.invest.domain.port.YandexRelease
import ru.enzolu.invest.domain.port.AnnualFigures
import ru.enzolu.invest.domain.port.AnnualReport
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.RateTable
import ru.enzolu.invest.domain.port.RateRow
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.run.RunReply
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewRunStatus

import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.digest.analysis.PriceMove
import ru.enzolu.invest.digest.analysis.PriceScan
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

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
    fun `shadow command is private and delegates only when explicitly wired`() {
        val bot = CommandRouter(
            portfolio,
            MarketCommand({ emptyMarket }, MarketRenderer()),
            check,
            shadow = { args -> "shadow:$args" },
        )

        bot.message(1, "/shadow status", false)!!.html shouldContain "Неизвестная команда"
        bot.handle(1, "/shadow status") shouldBe "shadow:status"
        bot.handle(1, "/shadow submit SBER") shouldBe "shadow:submit SBER"
    }

    @Test
    fun `fresh research needs an explicit private message and shares receipt deduplication`() {
        val calls = mutableListOf<String>()
        val command = DigestCommand("destination", fresh = { calls.add(it); RunReply.Delivered }) {
            calls.add(it)
            RunReply.Delivered
        }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, command)
        bot.message(1, "/digest fresh", false)!!.html shouldContain "Использование"
        bot.handle(1, "/digest fresh extra")!! shouldContain "Использование"
        bot.handle(1, "/digest fresh") shouldBe null
        bot.handle(1, "/digest") shouldBe null
        calls.size shouldBe 2
        calls.first() shouldBe calls.last()
    }

    @Test
    fun `digest debug is owner only`() {
        val command = DigestCommand("destination", debug = { "<b>unverified</b>" }) { RunReply.Delivered }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, command)

        bot.message(1, "/digest debug", false)!!.html shouldContain "Неизвестная команда"
        bot.handle(1, "/digest debug") shouldBe "<b>unverified</b>"
    }

    @Test
    fun `why is private and only reads valid observation numbers and strict dates`() {
        val seen = mutableListOf<Pair<Int, LocalDate?>>()
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            why = { number, day -> seen.add(number to day); "Разбор" })
        bot.message(1, "/why 1", false)!!.html shouldContain "Неизвестная команда"
        bot.message(1, "/help", false)!!.html shouldNotContain "/why"
        bot.handle("/help") shouldContain "/why"
        for (invalid in listOf("/why 0", "/why -1", "/why 1 31.02.2026", "/why 1 08.12.2026 extra")) {
            bot.handle(invalid) shouldContain "/why"
        }
        bot.handle("/why 1") shouldBe "Разбор"
        bot.handle("/why 2 08.12.2026") shouldBe "Разбор"
        seen shouldBe listOf(1 to null, 2 to LocalDate.of(2026, 12, 8))
    }

    @Test
    fun `private web scan never forwards arguments or reads holdings and only explicit search calls provider`() {
        var index = 0
        var searches = 0
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = error("rates")
            override fun mirror(item: Headline) = error("mirror")
            override fun interfaxIndex() = emptyList<Headline>().also { index++ }
        }
        val command = ResearchCommand({ error("holdings") }, pages = pages, macroSearch = {
            searches++
            emptyList()
        }) { error("feed") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        bot.handle("/help") shouldContain "/news web"
        bot.message(1, "/news web search", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news web search SBER") shouldContain "/news web"
        index shouldBe 0
        bot.handle("/news web") shouldContain "Интерфакс"
        bot.message(1, "/news web index", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news web index SBER") shouldContain "/news web index"
        bot.handle("/news web index") shouldContain "Проверка IMOEX"
        bot.message(1, "/news web fx", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news web fx SBER") shouldContain "/news web fx"
        bot.handle("/help") shouldContain "/news web fx"
        bot.handle("/news web fx") shouldContain "Проверка курсов ЦБ"
        searches shouldBe 0
        bot.handle("/news web search") shouldContain "Интерфакс"
        searches shouldBe 1
        index shouldBe 4
    }

    @Test
    fun `macro review uses six public pages once per report without provider or account calls`() {
        val at = Instant.parse("2026-12-16T04:30:00Z")
        var reads = 0
        var accounts = 0
        var model = 0
        var fail = false
        val quote = "Совет директоров Банка России 23 октября 2026 года принял решение сохранить ключевую ставку на уровне 14,00% годовых."
        val pages = object : ResearchPages {
            override fun mirror(item: Headline) = null
            override fun calendarPosts(source: ru.enzolu.invest.domain.port.CalendarSource): List<ru.enzolu.invest.domain.port.CalendarPost> {
                reads++
                if (fail) error("private")
                return emptyList()
            }
            override fun keyTable(): FetchedPage {
                reads++
                if (fail) error("private")
                return FetchedPage("https://www.cbr.ru/hd_base/KeyRate/", "15.12.2026 15,00", at)
            }
            override fun keyDecision(): FetchedPage {
                reads++
                return FetchedPage("https://www.cbr.ru/press/keypr/", if (fail) quote.replace("14,00", "99,00") else "$quote\nСледующее заседание Совета директоров Банка России, на котором будет рассматриваться вопрос об уровне ключевой ставки, запланировано на 12 февраля 2027 года. Время публикации пресс-релиза о решении Совета директоров Банка России и среднесрочного прогноза – 13:30 по московскому времени.", at)
            }
            override fun rates(source: RateSource): RateTable {
                reads++
                val raw = if (fail && source == RateSource.FINMARKET) "84,1234" else "83,3600"
                val row = "USD 1 Доллар США $raw"
                return RateTable(FetchedPage(source.url, row, at), LocalDate.parse("2026-12-16"),
                    listOf(RateRow("USD", raw, row)))
            }
        }
        val search = object : ru.enzolu.invest.domain.port.KeyRateSearch {
            override fun findTable() = true.also { model++ }
            override fun extract(text: String): Nothing? { model++; return null }
        }
        val command = ResearchCommand({ accounts++; emptyList() }, pages = pages, keySearch = search,
            clock = Clock.fixed(at, ZoneOffset.UTC)) { NewsPage(emptyList(), false) }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        bot.handle("/help") shouldContain "/news macro"
        bot.message(1, "/help", false)!!.html shouldNotContain "/news macro"
        bot.message(1, "/news macro", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news macro SBER") shouldContain "/news macro"
        bot.message(1, "/news macro history", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news macro history") shouldContain "История календаря недоступна"
        reads shouldBe 0
        val direct = bot.handle("/news macro")
        direct shouldContain "Решение от 23.10.2026"
        direct shouldContain "ИПЦ за неделю · 16.12.2026"
        direct shouldContain "данные ожидаются"
        direct shouldContain "Аукционы ОФЗ · 16.12.2026"
        direct shouldContain "расписание не подтверждено"
        direct shouldContain "Следующее заседание ЦБ · 12.02.2027"
        direct shouldContain "Архив"
        direct shouldContain "15.12.2026"
        direct shouldContain "15,00%"
        direct shouldContain "14,00%"
        direct shouldContain "USD · Курсы совпадают"
        direct shouldNotContain "Расхождение"
        direct shouldNotContain "извлёк ИИ"
        accounts shouldBe 0
        reads shouldBe 6
        fun button() = (bot.message(2, "/news")!!.markup as Markup.Inline).rows.flatten()
            .single { it.data.startsWith("macro:") }
        val key = button().data
        val action = bot.callback("q", key)!!
        reads shouldBe 6
        fail = true
        val partial = action()!!.html
        partial shouldContain "Не удалось проверить строку"
        partial shouldContain "USD · Расхождение"
        partial shouldNotContain "99,00"
        partial shouldNotContain "private"
        fail = false
        bot.callback("again", key)!!.invoke()!!.html shouldBe partial
        reads shouldBe 12
        button()
        bot.callback("old", key) shouldBe null
        bot.handle("/news macro") shouldBe direct
        reads shouldBe 18
        model shouldBe 0
        liveCalls shouldBe 0
    }

    @Test
    fun `key rate runs on explicit request only and refuses invented extraction or undated comparison`() {
        val at = Instant.parse("2026-12-16T04:30:00Z")
        var calls = 0
        val quote = "Совет директоров Банка России 23 октября 2026 года принял решение сохранить ключевую ставку на уровне 14,00% годовых."
        var rate = "14,00"
        var found = true
        val search = object : ru.enzolu.invest.domain.port.KeyRateSearch {
            override fun findTable(): Boolean { calls++; return found }
            override fun extract(text: String): ru.enzolu.invest.domain.port.RateExtraction {
                calls++
                text shouldBe quote
                return ru.enzolu.invest.domain.port.RateExtraction(quote, "2026-10-23", rate)
            }
        }
        val pages = object : ResearchPages {
            override fun mirror(item: Headline) = null
            override fun rates(source: RateSource) = null
            override fun keyDecision() = FetchedPage("https://www.cbr.ru/press/keypr/", "$quote\nСледующее заседание Совета директоров Банка России, на котором будет рассматриваться вопрос об уровне ключевой ставки, запланировано на 12 февраля 2027 года. Время публикации пресс-релиза о решении Совета директоров Банка России и среднесрочного прогноза – 13:30 по московскому времени.", at)
            override fun keyTable() = FetchedPage("https://www.cbr.ru/hd_base/KeyRate/", "15.12.2026 14,00", at)
        }
        val command = ResearchCommand({ error("no holdings") }, pages = pages, keySearch = search,
            clock = java.time.Clock.fixed(at, java.time.ZoneOffset.UTC)) { error("no feeds") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        bot.message(1, "/news keyrate", false)
        bot.handle("/news keyrate SBER")
        calls shouldBe 0
        val reply = bot.handle("/news keyrate")
        reply shouldContain "Решение от 23.10.2026"
        reply shouldContain "публикация решения в 13:30 МСК"
        reply shouldContain "Архив"
        reply shouldContain "15.12.2026"
        reply shouldContain "14,00%"
        reply shouldContain "ИИ"
        calls shouldBe 2
        rate = "15,00"
        val disagreement = bot.handle("/news keyrate")
        disagreement shouldContain "Расхождение"
        disagreement shouldContain "14,00%"
        disagreement shouldContain "15,00%"
        disagreement shouldNotContain "Данные совпадают"
        rate = "99,00"
        val invalid = bot.handle("/news keyrate")
        invalid shouldNotContain "99,00"
        invalid shouldContain "Извлечение не подтверждено"
        found = false
        val direct = bot.handle("/news keyrate")
        direct shouldContain "15.12.2026"
        direct shouldContain "Прямая проверка"
        direct shouldNotContain "99,00"
        liveCalls shouldBe 0
    }

    @Test
    fun `annual figures are private explicit and fail closed without reading accounts or news`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        bot.message(1, "/news financials PHOR", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news financials X5") shouldContain "/news financials PHOR"
        for (ticker in listOf("PLZL", "GMKN", "HYDR")) {
            bot.message(1, "/news financials $ticker", false)!!.html shouldContain "Неизвестная команда"
            bot.handle("/news financials $ticker") shouldContain "Показатели не удалось проверить"
            bot.handle("/news financials $ticker extra") shouldContain "/news financials $ticker"
            bot.callback("q", "news:financials:$ticker:other") shouldBe null
        }
        bot.handle("/news financials PHOR") shouldContain "Показатели не удалось проверить"
        liveCalls shouldBe 0
    }

    @Test
    fun `issuer actions defer reads and describe changes in original units without account refresh`() {
        val calls = mutableListOf<String>()
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            fun usd(value: String) = Money.of(value, CurrencyCode.USD)
            override fun polyusFigures(): List<PolyusYear> {
                calls += "PLZL"
                return (2023..2025).map {
                    PolyusYear(it, usd("100000000"), 5000 - it, usd(if (it == 2025) "120" else "100"))
                }
            }
            override fun nornickelFigures(): List<AnnualFigures> {
                calls += "GMKN"
                return (2024..2025).map {
                    AnnualFigures(it, usd("200000000"), usd("10000000"), usd("50000000"),
                        usd(if (it == 2025) "50000000" else "100000000"), (2026 - it).toBigDecimal())
                }
            }
            override fun rusHydroFigures(): List<RusHydroYear> {
                calls += "HYDR"
                return (2023..2025).map {
                    RusHydroYear(it, Money.of("2000000000", CurrencyCode.RUB), Ratio.ofPercent("20"),
                        Money.of(if (it == 2025) "1000000000" else "-1000000000", CurrencyCode.RUB),
                        Ratio.ofPercent(if (it == 2025) "10" else "-10"))
                }
            }
        }
        val command = ResearchCommand({ emptyList() }, pages = pages) { NewsPage(emptyList(), false) }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val rows = (bot.message(1, "/news")!!.markup as Markup.Inline).rows.flatten()
        val issuers = listOf("PLZL", "GMKN", "HYDR")
        val actions = issuers.map { ticker ->
            bot.callback("q", rows.single { it.data == "news:financials:$ticker" }.data)!!
        }
        calls.size shouldBe 0
        val replies = actions.map { it()!!.html }
        calls shouldBe issuers
        replies[0] shouldContain "<b>Риски</b>\nПроизводство золота снизилось."
        replies[0] shouldNotContain "Положительные изменения"
        replies[0] shouldContain "Затраты на унцию выросли."
        replies[0] shouldContain "120 · +20,0 %"
        replies[1] shouldContain "млн долл. США"
        replies[1] shouldContain "<b>Положительные изменения</b>\nЧистый долг снизился. Долговая нагрузка снизилась."
        replies[1] shouldNotContain "Риски"
        replies[1] shouldNotContain "₽"
        replies[2] shouldContain "<b>Положительные изменения</b>\nУбыток сменился прибылью. Чистая маржа стала положительной."
        replies[2] shouldNotContain "Риски"
        replies[2] shouldContain "1,0 · год назад -1,0"
        replies[2] shouldContain "+20,00 п.п."
        issuers.forEachIndexed { i, ticker -> bot.handle("/news financials $ticker") shouldBe replies[i] }
        calls shouldBe issuers + issuers
        liveCalls shouldBe 0
    }

    @Test
    fun `rising debt and falling leverage are separate even when every other measure improves`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun nornickelFigures(): List<AnnualFigures> {
                fun usd(millions: Int) = Money.of("${millions}000000", CurrencyCode.USD)
                return listOf(
                    AnnualFigures(2024, usd(300), usd(40), usd(100), usd(200), "2.0".toBigDecimal()),
                    AnnualFigures(2025, usd(400), usd(50), usd(150), usd(225), "1.5".toBigDecimal()),
                )
            }
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val report = bot.handle("/news financials GMKN")
        report shouldContain "<b>Риски</b>\nЧистый долг вырос."
        report.substringAfter("<b>Положительные изменения</b>") shouldContain "EBITDA выросла. Долговая нагрузка снизилась."
        report shouldContain "Чистый долг 225,0 · +12,5 %"
        report shouldContain "за 12 мес. 1,5× · -0,5×"
    }

    @Test
    fun `a smaller loss is progress but still a risk and break even is distinct from profit`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun yandexReleases(year: Int?) = listOf(YandexRelease(2026, 3))
            override fun yandexFigures(release: YandexRelease): YandexFigures {
                fun rub(billions: Int) = Money.of("${billions}000000000", CurrencyCode.RUB)
                val prior = GroupResults(rub(10), rub(-2), rub(1))
                return YandexFigures(prior.copy(profit = rub(-1)), prior.copy(profit = rub(0)),
                    rub(1), "0.2".toBigDecimal(), prior, prior)
            }
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages,
            clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val report = bot.handle("/news financials YDEX")
        val quarter = report.substringBefore("9 месяцев 2026")
        quarter shouldContain "<b>Риски</b>\nЗа период сохранился чистый убыток."
        quarter shouldContain "<b>Положительные изменения</b>\nУбыток сократился."
        val cumulative = report.substringAfter("9 месяцев 2026")
        cumulative shouldNotContain "Риски"
        cumulative shouldContain "<b>Положительные изменения</b>\nЧистая прибыль равна нулю."
        cumulative shouldNotContain "сменился прибылью"
    }

    @Test
    fun `a missing quarter comparison leaves only the cumulative signals and stable figures stay neutral`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun yandexReleases(year: Int?) = listOf(YandexRelease(2026, 2))
            override fun yandexFigures(release: YandexRelease): YandexFigures {
                val unit = Money.of("1000000000", CurrencyCode.RUB)
                val quarter = GroupResults(unit, unit, unit)
                val half = GroupResults(unit + unit, unit, unit)
                return YandexFigures(quarter, half, unit, "0.2".toBigDecimal(),
                    priorCumulative = half.copy(revenue = half.revenue + unit))
            }
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages,
            clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val report = bot.handle("/news financials YDEX")
        report.substringBefore("6 месяцев 2026") shouldContain "Нет сопоставимых данных"
        report.substringBefore("6 месяцев 2026") shouldNotContain "Риски"
        report.substringAfter("6 месяцев 2026") shouldContain "<b>Риски</b>\nВыручка снизилась."
        report shouldContain "<b>Без изменений</b>\nЧистая прибыль, скорректированная EBITDA"
        report shouldNotContain "Положительные изменения"
    }

    @Test
    fun `quarter requests require private chat and exact supported period without account or feed reads`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages, clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        bot.message(1, "/news financials YDEX", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news financials YDEX") shouldContain "Показатели не удалось проверить"
        bot.handle("/news financials YDEX 2026Q1") shouldContain "https://ir.yandex.ru/financial-releases"
        bot.handle("/news financials YDEX 2025Q4") shouldContain "Показатели не удалось проверить"
        bot.handle("/news financials YDEX 2026Q4") shouldContain "/news financials YDEX"
        liveCalls shouldBe 0
    }

    @Test
    fun `Yandex buttons defer discovery and keep adjusted debt separate from quarterly income`() {
        val calls = mutableListOf<YandexRelease>()
        val indexes = mutableListOf<Int?>()
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun yandexReleases(year: Int?): List<YandexRelease> {
                indexes += year
                return (3 downTo 1).map { YandexRelease(2026, it) }
            }
            override fun yandexFigures(release: YandexRelease): YandexFigures {
                calls += release
                if (release == YandexRelease(2026, 2)) error("private")
                fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
                val quarter = GroupResults(rub("10000000000"), rub("2200000000"), rub("3400000000"))
                val cumulative = if (release == YandexRelease(2026, 1)) null else quarter.copy(revenue = rub("30100000000"))
                val prior = GroupResults(rub("8000000000"), rub("-1000000000"), rub("0"))
                return YandexFigures(quarter, cumulative, rub("1600000000"), "0.005".toBigDecimal(),
                    prior, cumulative?.copy(revenue = rub("28000000000"), adjustedEbitda = rub("4000000000")))
            }
        }
        val command = ResearchCommand({ emptyList() }, pages = pages, clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)) { NewsPage(emptyList(), false) }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val rows = (bot.message(1, "/news")!!.markup as Markup.Inline).rows
        val open = bot.callback("q", rows.flatten().single { it.data == "news:financials:YDEX" }.data)!!
        indexes.size shouldBe 0
        bot.callback("q", "news:YDEX:2026Q4") shouldBe null
        bot.handle("/news financials YDEX 2026Q1 extra")
        bot.message(1, "/news financials YDEX", false)
        calls.size shouldBe 0
        val reply = open()!!
        indexes shouldBe listOf<Int?>(null)
        reply.html shouldContain "III квартал 2026"
        reply.html shouldContain "Выручка 10,0 · +25,0 %"
        reply.html shouldContain "Чистая прибыль 2,2 · год назад -1,0"
        val quarter = reply.html.substringBefore("9 месяцев 2026")
        quarter shouldContain "<b>Положительные изменения</b>\nВыручка выросла. Убыток сменился прибылью."
        quarter shouldContain "Скорректированная EBITDA выросла."
        quarter shouldNotContain "Риски"
        reply.html.substringAfter("9 месяцев 2026") shouldContain "<b>Риски</b>\nСкорректированная EBITDA снизилась."
        reply.html.substringAfter("9 месяцев 2026") shouldContain "<b>Без изменений</b>\nЧистая прибыль"
        reply.html shouldContain "Скорректированная EBITDA 3,4 · год назад 0,0"
        reply.html.substringAfter("На 30.09.2026") shouldNotContain "%"
        reply.html shouldContain "9 месяцев 2026"
        reply.html shouldContain "Выручка 30,1 · +7,5 %"
        reply.html shouldContain "Чистая прибыль 2,2"
        reply.html shouldContain "Скорректированная EBITDA 3,4"
        reply.html shouldContain "Скорректированный чистый долг 1,6"
        reply.html shouldContain "0,005×"
        val periods = (reply.markup as Markup.Inline).rows.flatten()
        val first = bot.callback("q", periods.single { it.data == "news:YDEX:2026Q1" }.data)!!
        calls shouldBe listOf(YandexRelease(2026, 3))
        val q1 = first()!!.html
        q1 shouldContain "31.03.2026"
        q1 shouldNotContain "месяцев 2026"
        val q2 = bot.handle("/news financials YDEX 2026Q2")
        q2 shouldContain "Показатели не удалось проверить"
        q2 shouldNotContain "private"
        bot.handle("/news financials YDEX 2025Q4") shouldContain "Показатели не удалось проверить"
        indexes shouldBe listOf(null, 2026, 2026, 2025)
        calls shouldBe listOf(YandexRelease(2026, 3), YandexRelease(2026, 1), YandexRelease(2026, 2))
    }

    @Test
    fun `annual debt rounding is disclosed only when components differ from the published total`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun yandexReleases(year: Int?) = listOf(YandexRelease(2025, 4), YandexRelease(2025, 3))
            override fun yandexFigures(release: YandexRelease): YandexFigures {
                val amount = Money.of("47700000000", CurrencyCode.RUB)
                val group = GroupResults(amount, amount, amount)
                return YandexFigures(group, group, amount, "0.2".toBigDecimal(), roundedDebt = release.quarter == 4)
            }
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages,
            clock = Clock.fixed(Instant.parse("2026-12-17T00:00:00Z"), ZoneOffset.UTC)) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val annual = bot.handle("/news financials YDEX 2025Q4")
        annual shouldNotContain "Риски"
        annual shouldNotContain "Положительные изменения"
        annual shouldContain "Скорректированный чистый долг 47,7"
        annual shouldContain "Сумма по округлённым компонентам отличается от итога на 0,1 млрд ₽."
        bot.handle("/news financials YDEX 2025Q3") shouldNotContain "отличается от итога"
    }

    @Test
    fun `latest Yandex button rolls forward and skips unpublished quarters without substituting a report`() {
        val calls = mutableListOf<String>()
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun yandexReleases(year: Int?): List<YandexRelease> {
                calls += "index $year"
                return listOf(YandexRelease(2027, 3), YandexRelease(2027, 1))
            }
            override fun yandexFigures(release: YandexRelease): YandexFigures? {
                calls += release.code
                return null
            }
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages,
            clock = Clock.fixed(Instant.parse("2027-10-30T00:00:00Z"), ZoneOffset.UTC)) { error("no news") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val show = bot.callback("q", "news:financials:YDEX")!!
        bot.callback("q", "news:YDEX:2027Q4") shouldBe null
        bot.callback("q", "news:YDEX:2027Q2?x") shouldBe null
        calls.size shouldBe 0
        val reply = show()!!
        reply.html shouldContain "year=2027&amp;report=q3"
        (reply.markup as Markup.Inline).rows.flatten().map { it.data }.filter { it.startsWith("news:YDEX:") } shouldBe
            listOf("news:YDEX:2027Q1")
        bot.handle("/news financials YDEX 2027Q2") shouldNotContain "report=q"
        calls shouldBe listOf("index null", "2027Q3", "index 2027")
    }

    @Test
    fun `Magnit financials are an explicit private action and hide unavailable figures`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
        }
        val command = ResearchCommand({ error("no accounts") }, pages = pages) { error("no feed") }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        bot.message(1, "/news financials MGNT", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/news financials MGNT") shouldContain "Показатели не удалось проверить"
        bot.handle("/news financials MGNT extra") shouldContain "/news financials MGNT"
        liveCalls shouldBe 0
    }

    @Test
    fun `Magnit button defers reads and compares margins in points and amounts in percent`() {
        var calls = 0
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun magnitFigures(): List<MagnitYear> {
                calls++
                if (calls > 2) error("private")
                fun rub(value: String) = Money.of(value, CurrencyCode.RUB)
                return (2022..2026).map { year ->
                    MagnitYear(year, rub(if (year == 2026) "110000000000" else "100000000000"),
                        Ratio.ofPercent(if (year == 2026) "4.8" else "5.2"), Ratio.ofPercent(if (year == 2026) "-0.5" else "1.6"),
                        rub("5000000000"), (if (year == 2026) "2.9" else "1.5").toBigDecimal())
                }
            }
        }
        val command = ResearchCommand({ emptyList() }, pages = pages) { NewsPage(emptyList(), false) }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val rows = (bot.message(1, "/news")!!.markup as Markup.Inline).rows
        val show = bot.callback("q", rows.flatten().single { it.data == "news:financials:MGNT" }.data)!!
        bot.message(1, "/news financials MGNT", false)
        calls shouldBe 0
        val text = show()!!.html
        text shouldBe bot.handle("/news financials MGNT")
        text shouldContain "2022–2026"
        text shouldContain "<b>Положительные изменения</b>\nВыручка выросла."
        text shouldContain "<b>Риски</b>\nМаржа EBITDA снизилась."
        text.substringBefore("<b>2026 год") shouldNotContain "Капзатраты"
        text shouldContain "Чистая маржа стала отрицательной."
        text shouldContain "Долговая нагрузка выросла."
        text shouldContain "Выручка 110 · +10,0 %"
        text shouldContain "Маржа чистой прибыли -0,5 % · -2,10 п.п."
        text shouldContain "Чистый долг / EBITDA 2,9× · +1,4×"
        text shouldContain "https://www.magnit.com/ru/shareholders-and-investors/key-figures/"
        text shouldNotContain "Чистая прибыль "
        val unavailable = bot.handle("/news financials MGNT")
        unavailable shouldContain "Показатели не удалось проверить"
        unavailable shouldNotContain "private"
        calls shouldBe 3
    }

    @Test
    fun `annual button defers reads until acknowledgement and reports historical years with source`() {
        var calls = 0
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun latestAnnualReport() = AnnualReport(2025)
            override fun annualFigures(report: AnnualReport): List<AnnualFigures> {
                calls++
                report shouldBe AnnualReport(2025)
                if (calls > 2) error("private")
                fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
                return report.years.map {
                    AnnualFigures(it, rub("1245600000"), rub(if (it == 2025) "45200000" else "40000000"), rub("100000000"),
                        rub("180000000"), "1.8".toBigDecimal())
                }
            }
        }
        val command = ResearchCommand({ emptyList() }, pages = pages) { NewsPage(emptyList(), false) }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val rows = (bot.message(1, "/news")!!.markup as Markup.Inline).rows
        val verify = bot.callback("q", rows.flatten().single { it.data == "news:financials:PHOR" }.data)!!
        bot.callback("q", "news:financials:X5") shouldBe null
        bot.message(1, "/news financials PHOR", false)
        bot.handle("/news financials PHOR extra")
        calls shouldBe 0
        val reply = verify()!!.html
        calls shouldBe 1
        reply shouldBe bot.handle("/news financials PHOR")
        reply shouldContain AnnualReport(2025).url
        reply shouldContain "2025"
        reply shouldContain "2023"
        reply.replace('\u00a0', ' ') shouldContain "1 245,6"
        reply shouldContain "Чистая прибыль 45,2 · +13,0 %"
        reply shouldContain "<b>Положительные изменения</b>\nЧистая прибыль выросла."
        reply shouldNotContain "Риски"
        reply shouldContain "<b>Без изменений</b>\nВыручка, EBITDA, чистый долг, долговая нагрузка"
        reply.substringAfter("2023 год").substringBefore("Годовой отчёт") shouldNotContain "%"
        reply shouldContain "1,8×"
        reply shouldContain "млн ₽"
        val failed = bot.handle("/news financials PHOR")
        failed shouldContain "Показатели не удалось проверить"
        failed shouldNotContain "private"
        calls shouldBe 3
        liveCalls shouldBe 0
    }

    @Test
    fun `rate comparison is private on demand and handles disagreement different dates and outages`() {
        val at = Instant.parse("2026-12-16T04:30:00Z")
        var second = "83,36"
        var day = "2026-12-16"
        var offline = false
        var calls = 0
        val pages = object : ResearchPages {
            override fun mirror(item: Headline) = null
            override fun rates(source: RateSource): RateTable {
                calls++
                val cbr = source == RateSource.CBR
                if (offline && cbr) error("private")
                val raw = if (cbr) "83,3600" else second
                val date = java.time.LocalDate.parse(if (cbr) "2026-12-16" else day)
                val quote = "USD 1 Доллар США $raw"
                return RateTable(FetchedPage(source.url, quote, at), date, listOf(RateRow("USD", raw, quote)))
            }
        }
        val command = ResearchCommand({ emptyList() }, pages = pages,
            clock = java.time.Clock.fixed(at, java.time.ZoneOffset.UTC)) { NewsPage(emptyList(), false) }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = command)
        val rows = (bot.message(1, "/news")!!.markup as Markup.Inline).rows
        val verify = bot.callback("q", rows.flatten().single { it.data == "news:rates" }.data)!!
        bot.message(1, "/news rates", false)
        calls shouldBe 0
        verify()!!.html shouldContain "Курсы совпадают"
        calls shouldBe 2
        second = "84,1234"
        val conflict = bot.handle("/news rates")
        conflict shouldContain "Расхождение"
        conflict shouldContain "84,1234"
        conflict shouldContain "83,3600"
        conflict shouldNotContain "Курсы совпадают"
        day = "2026-12-10"
        val stale = bot.handle("/news rates")
        stale shouldContain "Разные даты"
        stale shouldContain "Архив"
        stale shouldNotContain "Расхождение"
        offline = true
        val partial = bot.handle("/news rates")
        partial shouldContain "Банк России недоступен"
        partial shouldContain "Финмаркет"
        partial shouldNotContain "private"
        liveCalls shouldBe 0
    }

    @Test
    fun `news buttons only fetch offered publications after acknowledgement and escape the excerpt`() {
        val item = Headline(123, "Тема", Instant.parse("2026-12-01T20:59:00Z"))
        var calls = 0
        val source = object : NewsSource {
            override fun headlines() = NewsPage(listOf(item), false)
            override fun article(expected: Headline): Publication? {
                expected shouldBe item
                calls++
                if (calls == 3) return null
                val at = if (calls == 1) "2026-12-03T20:59:00Z" else "2026-12-03T21:00:00Z"
                return Publication("<текст> & факты", Instant.parse(at))
            }
        }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            research = ResearchCommand({ emptyList() }, source = source))
        val page = bot.message(1, "/news")!!
        val key = (page.markup as Markup.Inline).rows.first().single().data
        bot.callback("q", "news:999") shouldBe null
        val fetch = bot.callback("q", key)!!
        calls shouldBe 0
        val html = fetch()!!.html
        html shouldContain "&lt;текст&gt; &amp; факты"
        html shouldContain "последние 3 дня"
        html shouldContain "Дата события не установлена"
        bot.callback("r", key)!!.invoke()!!.html shouldContain "Архив"
        bot.callback("s", key)!!.invoke()!!.html shouldContain "Не удалось сверить"
        liveCalls shouldBe 0
    }

    @Test fun `assistant uses only authorized free text and deep skips deterministic shortcuts`() {
        val calls = mutableListOf<String>()
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            research = ResearchCommand({ emptyList() }) { NewsPage(emptyList(), false) },
            assistant = { text, deep -> calls += "$text/$deep"; "ответ" })
        bot.message(1, "/deep Цена SBER", false)
        bot.message(2, "Цена SBER", false)
        bot.handle("/unknown Сбер")
        bot.handle("/deep") shouldContain "/deep"
        bot.handle("Сколько у меня SBER?")
        bot.handle("/check")
        bot.handle("Цена SBER")
        bot.handle("/cancel")
        calls shouldBe emptyList()
        bot.handle("/help") shouldContain "/deep"
        bot.handle("Цена SBER") shouldBe "ответ"
        bot.handle("/deep Сколько у меня SBER?") shouldBe "ответ"
        calls shouldBe listOf("Цена SBER/false", "Сколько у меня SBER?/true")
    }

    @Test
    fun `guided and non-interactive text never starts reports or feed reads`() {
        val reads = mutableListOf<String>()
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand(income = { _, _ ->
                reads += "income"
                IncomePages { _, _ -> IncomeText("income") }
            }) { reads += it.name; it.name },
            research = ResearchCommand({ reads += "portfolio"; emptyList() }) {
                reads += "news"
                NewsPage(emptyList(), false)
            })
        val inputs = listOf("Мои доходы?", "Мои дивиденды?", "Какие события?", "Какие новости?", "Сколько у меня SBER?")
        inputs.forEach { bot.message(1, it, false) }
        reads shouldBe emptyList()
        bot.handle("/check")
        for (input in inputs) {
            bot.handle(input)
            bot.checking shouldBe true
        }
        reads shouldBe emptyList()
    }

    @Test
    fun `event research is private and skips all public requests without local triggers`() {
        var scans = 0
        var feeds = 0
        val research = ResearchCommand({ emptyList() }, moves = { _, _ ->
            scans++
            PriceScan(LocalDate.parse("2026-12-02"), 0, 0, emptyList())
        }) {
            feeds++
            NewsPage(emptyList(), false)
        }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = research)
        bot.message(1, "/news events", false)!!.html shouldContain "Неизвестная команда"
        bot.handle("/help") shouldContain "/news events"
        bot.message(1, "/help", false)!!.html shouldNotContain "/news events"
        bot.handle("/news events SBER") shouldContain "/news events"
        scans shouldBe 0
        val empty = bot.handle("/news events")
        empty shouldContain "Нет событий для поиска"
        empty shouldContain "Календарь акций отключён"
        scans shouldBe 1
        feeds shouldBe 0
        fun eventButton() = (bot.message(2, "/news")!!.markup as Markup.Inline).rows.flatten().single { it.data.startsWith("events:") }
        val button = eventButton()
        val action = bot.callback("q", button.data)!!
        scans shouldBe 2
        action()!!.html shouldContain "Нет событий для поиска"
        scans shouldBe 2
        feeds shouldBe 1
        eventButton()
        bot.callback("old", button.data) shouldBe null
    }

    @Test
    fun `movement review uses only offered exact same-day matches once per report with a two-article budget`() {
        val now = Instant.parse("2026-12-01T22:00:00Z")
        val share = Instrument(InstrumentUid("one"), "f", "SBER", "TQBR", "RU0009029540",
            InstrumentType.SHARE, "<bank>", null, 10, CurrencyCode.RUB, null, emptySet(), null, now)
        val day = LocalDate.parse("2026-12-02")
        val held = listOf(share, share.copy(uid = InstrumentUid("two"), ticker = "BBBB", isin = null),
            share.copy(uid = InstrumentUid("three"), ticker = "CCCC", isin = null))
        val scan = PriceScan(day, 3, 3, held.map { PriceMove(it.uid, it.ticker, "TQBR", Ratio("0.04".toBigDecimal())) })
        val articles = mutableListOf<Int>()
        var feeds = 0
        val source = object : NewsSource {
            override fun headlines(): NewsPage {
                feeds++
                val old = Headline(9, "SBER", now.minusSeconds(86400))
                return NewsPage(if (feeds == 1) listOf(old, Headline(1, "SBER", now), Headline(2, "SBER", now),
                    Headline(3, "BBBB", now), Headline(4, "CCCC", now)) else listOf(old), false)
            }
            override fun article(expected: Headline): Publication {
                articles += expected.id
                if (expected.id == 1) error("private")
                return Publication("Сообщение <биржи>", now)
            }
        }
        val rub = Money.of("100", CurrencyCode.RUB)
        val snapshot = PortfolioSnapshot(1, day, now, rub, rub,
            held.map { Position(it.uid, "2".toBigDecimal(), rub, null, null, null, null) })
        val sync = AccountSync(Account(1, "test", AccountKind.REAL, "A", true),
            snapshot, ConsistencyReport(emptyList(), true), held.associateBy { it.uid }, 0)
        val research = ResearchCommand({ listOf(sync) }, moves = { _, _ -> scan }, source = source)
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = research)
        fun buttons() = (bot.message(1, "Какие новости?")!!.markup as Markup.Inline).rows.flatten()
        val first = buttons()
        val key = first.single { it.data.startsWith("moves:") }.data
        val run = bot.callback("q", key)!!
        articles.size shouldBe 0
        val reply = run()!!.html
        reply shouldContain "Причина движения не установлена"
        reply shouldContain "Не удалось сверить"
        reply shouldContain "Сообщение &lt;биржи&gt;"
        reply shouldNotContain "private"
        bot.callback("repeat", key)!!.invoke()!!.html shouldBe reply
        val events = first.single { it.data.startsWith("events:") }.data
        val related = bot.callback("events", events)!!.invoke()!!.html
        related shouldContain "движение цены"
        related shouldContain "Сообщение &lt;биржи&gt;"
        bot.callback("again", events)!!.invoke()!!.html shouldBe related
        articles shouldBe listOf(1, 3)
        feeds shouldBe 1
        buttons().none { it.data.startsWith("moves:") } shouldBe true
        bot.callback("old", key) shouldBe null
    }

    @Test
    fun `natural news replaces offered articles and supports deferred fetch`() {
        var item = Headline(123, "Тема", Instant.parse("2026-12-01T20:59:00Z"))
        var calls = 0
        val source = object : NewsSource {
            override fun headlines() = NewsPage(listOf(item), false)
            override fun article(expected: Headline): Publication {
                expected shouldBe item
                calls++
                return Publication("Новая публикация", item.publishedAt)
            }
        }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            research = ResearchCommand({ emptyList() }, source = source))
        fun key(input: String) = (bot.message(1, input)!!.markup as Markup.Inline)
            .rows.flatten().single { it.data.startsWith("news:") }.data
        val old = key("/news")
        item = item.copy(id = 124)
        val current = key("Какие новости?")
        bot.callback("old", old) shouldBe null
        val fetch = bot.callback("current", current)!!
        calls shouldBe 0
        fetch()!!.html shouldContain "Новая публикация"
        calls shouldBe 1
    }

    @Test
    fun `only explicit dividend actions can refresh`() {
        var refreshes = 0
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand(refreshDividends = { refreshes++; "live" }) { it.name })
        bot.handle("Мои дивиденды?") shouldBe "DIVIDENDS"
        bot.handle("/dividends extra")
        bot.handle("/check")
        bot.handle("Сколько дивидендов я получил?")
        refreshes shouldBe 0
        bot.handle("/dividends") shouldBe "live"
        bot.callback("q", "n1:dividends")!!.invoke()!!.html shouldBe "live"
        refreshes shouldBe 2
    }

    @Test
    fun `natural corporate reports include the same navigation as commands`() {
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand { it.name })
        bot.message(1, "Какие события?") shouldBe bot.message(2, "/calendar")
        bot.message(3, "Мои дивиденды?") shouldBe bot.message(4, "/dividends")
    }

    @Test
    fun `owner research shortcuts use stored data and respect active checks`() {
        val research = ru.enzolu.invest.digest.render.ResearchCommand({ emptyList() }) {
            ru.enzolu.invest.domain.port.NewsPage(emptyList(), false)
        }
        val bot = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, research = research)
        bot.handle("/news") shouldContain "пуста"
        bot.handle("Какие новости?") shouldContain "пуста"
        bot.handle("как дела?") shouldContain "Сколько у меня SBER?"
        bot.handle("/help") shouldContain "Сколько у меня SBER?"
        bot.handle("/help") shouldContain "Какая моя позиция по SBER TQBR?"
        bot.handle("/position SBER") shouldBe bot.handle("Сколько у меня SBER?")
        bot.handle("/position SBER") shouldContain "не найдена"
        bot.message(1, "/news", false)!!.html shouldNotContain "пуста"
        bot.handle("/check")
        bot.handle("Сколько у меня SBER?") shouldNotContain "не найдена"
        liveCalls shouldBe 0
    }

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
        rows.flatten().map { it.data } shouldBe listOf("n1:portfolio_details", "n1:income", "n1:dividends", "n1:calendar", "n1:digest")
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
    fun `dividend buttons open separate reports only when enabled and resolve without reading`() {
        val reads = mutableListOf<String>()
        val full = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand { reads += it.name; it.name })
        val buttons = (full.message(1, "/dividends")!!.markup as Markup.Inline).rows
        buttons.map { row -> row.map { it.text } } shouldBe listOf(
            listOf("📋 Подробности выплат", "📜 История"), listOf("📅 Календарь", "💰 Доходы"),
        )
        for ((button, page) in buttons.first().zip(listOf("DIVIDEND_DETAILS", "DIVIDEND_HISTORY"))) {
            router.callback("disabled", button.data) shouldBe null
            full.callback("extra", button.data + ":123") shouldBe null
            val before = reads.size
            val action = full.callback("next", button.data)!!
            reads.size shouldBe before
            val reply = action()!!
            reply.html shouldBe page
            val back = (reply.markup as Markup.Inline).rows.flatten().single { it.data == "n1:dividends" }
            full.callback("back", back.data)!!.invoke()!!.html shouldBe "DIVIDENDS"
        }
        liveCalls shouldBe 0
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
                    val reply = instance.callback("3", button.data)!!.invoke()
                    if (target == "portfolio_details") {
                        name shouldBe "portfolio"
                        reply shouldBe instance.message(3, "/portfolio full")
                        instance.handle("/$target") shouldContain "Неизвестная команда"
                    } else if (target in listOf("dividend_details", "dividend_history")) {
                        name shouldBe "dividends"
                        reply!!.html shouldBe target.uppercase()
                        instance.handle("/$target") shouldContain "Неизвестная команда"
                    } else {
                        (target in commands) shouldBe true
                        reply shouldBe instance.message(3, "/$target")
                    }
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
    fun `digest test requires explicit private message and uses the same receipt namespace`() {
        val tests = mutableListOf<String>()
        val regular = mutableListOf<String>()
        val digest = DigestCommand("dest", testPreview = { tests += it; RunReply.Delivered }) {
            regular += it
            RunReply.Delivered
        }
        val commands = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, digest)
        commands.message(44, "/digest test", interactive = false)?.html shouldBe "Использование: /digest"
        commands.handle(45, "/digest test extra") shouldBe "Использование: /digest"
        commands.handle(42, "/digest@enzolu_invest_bot test") shouldBe null
        commands.handle(42, "/digest") shouldBe null
        tests shouldBe listOf("2bc8f87ed68421f1a58459241f85df0c258d1ed171dc769fbc02fc950fc4d863")
        regular shouldBe tests
    }

    @Test
    fun `digest command accepts Telegram suffix and rejects arguments`() {
        var received: String? = null
        val digest = DigestCommand("dest") { key -> received = key; RunReply.Delivered }
        val withDigest = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check, digest)

        withDigest.handle(42, "/digest@enzolu_invest_bot") shouldBe null
        received shouldBe "2bc8f87ed68421f1a58459241f85df0c258d1ed171dc769fbc02fc950fc4d863"
        withDigest.handle(43, "/digest test") shouldBe "Использование: /digest"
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
        router.handle("Какие у меня дивиденды?") shouldBe "DIVIDENDS"
        router.handle("Какие события?") shouldBe "CALENDAR"
        router.handle("/income 2024") shouldBe "Команда /income не принимает аргументы."
        router.handle("/income@investbot\t2024") shouldBe "Команда /income не принимает аргументы."
        router.handle("/check\tbuy") shouldBe "Неизвестная команда. Список команд: /help"
        router.handle("/help").contains("/calendar") shouldBe true
        router.handle("/help") shouldContain "/income"
        router.handle("/help") shouldContain "/dividends"
        pagesRead shouldBe 5
    }

    @Test
    fun `income command renders default report and navigates its snapshot without rereading`() {
        val periods = mutableListOf<Pair<LocalDate?, LocalDate>>()
        val provider: (LocalDate?, LocalDate) -> IncomePages = { from, to ->
            periods += from to to
            object : IncomePages {
                override fun render(page: IncomePage, index: Int) = IncomeText("$page:$index", if (page == IncomePage.DETAILS) 2 else 1,
                    if (page == IncomePage.LOSERS) listOf(IncomeDetailButton("TEST", 1)) else emptyList())
            }
        }
        val full = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand(income = provider, clock = Clock.fixed(
                Instant.parse("2026-01-15T10:00:00Z"), ZoneOffset.UTC,
            )) { it.name },
        )

        val reply = full.message(1, "/income")!!
        reply.html shouldBe "SUMMARY:0"
        periods shouldBe listOf(LocalDate.parse("2026-01-01") to LocalDate.parse("2026-01-15"))
        val buttons = (reply.markup as Markup.Inline).rows.flatten()
        buttons.map { it.text }.contains("По дням") shouldBe true
        buttons.map { it.text }.contains("Детализация") shouldBe true
        buttons.map { it.text }.contains("Прибыльные") shouldBe true
        buttons.map { it.text }.contains("Убыточные") shouldBe true
        buttons.map { it.text }.contains("Период") shouldBe true
        buttons.map { it.text }.contains("За 90 дней") shouldBe false

        val periodMenu = full.callback("period-menu", buttons.single { it.text == "Период" }.data)!!.invoke()!!
        val periodsMenuButtons = (periodMenu.markup as Markup.Inline).rows.flatten()
        periodsMenuButtons.map { it.text }.contains("За 90 дней") shouldBe true
        periodsMenuButtons.map { it.text }.contains("С начала года") shouldBe true
        periodsMenuButtons.map { it.text }.contains("Свои даты") shouldBe true
        full.callback("custom-usage", periodsMenuButtons.single { it.text == "Свои даты" }.data)!!.invoke()!!.html shouldBe
            "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"

        val daily = buttons.single { it.text == "По дням" }
        val next = full.callback("daily", daily.data)!!
        periods.size shouldBe 1
        next()!!.html shouldBe "DAYS:0"
        periods.size shouldBe 1

        val losers = full.callback("loss", buttons.single { it.text == "Убыточные" }.data)!!.invoke()!!
        val security = (losers.markup as Markup.Inline).rows.flatten().single { it.text == "TEST" }
        security.data shouldNotContain "TEST"
        full.callback("stock", security.data)!!.invoke()!!.html shouldContain "DETAILS:1"
        full.handle("/help") shouldContain "/income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"
        val details = full.callback("details", buttons.single { it.text == "Детализация" }.data)!!.invoke()!!
        details.html shouldBe "Страница 1 из 2\nDETAILS:0"
        val detailsButtons = (details.markup as Markup.Inline).rows.flatten()
        detailsButtons.map { it.text }.contains("Итоги") shouldBe true
        val forward = detailsButtons.single { it.text == "Далее →" }
        full.callback("next-page", forward.data)!!.invoke()!!.html shouldBe "Страница 2 из 2\nDETAILS:1"
        periods.size shouldBe 1
        full.message(6, "Сколько я заработал?")!!.html shouldBe "SUMMARY:0"
        liveCalls shouldBe 0
    }

    @Test
    fun `income period callbacks and strict custom date range remain local and separate from check`() {
        val periods = mutableListOf<Pair<LocalDate?, LocalDate>>()
        val fixedClock = Clock.fixed(Instant.parse("2026-12-15T10:00:00Z"), ZoneOffset.UTC)
        val full = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand(
                income = { from, to -> periods += from to to; IncomePages { page, _ -> IncomeText("$page ${from ?: "all"} $to") } },
                clock = fixedClock,
            ) { it.name },
        )

        fun choose(label: String) {
            val summary = full.message(1, "/income")!!
            val summaryButtons = (summary.markup as Markup.Inline).rows.flatten()
            val periodMenu = full.callback("open-periods", summaryButtons.single { it.text == "Период" }.data)!!.invoke()!!
            val periodButtons = (periodMenu.markup as Markup.Inline).rows.flatten()
            val action = full.callback("period", periodButtons.single { it.text == label }.data)!!
            periods.clear()
            action()!!.html shouldContain "SUMMARY"
        }

        choose("За 2025 год")
        periods shouldBe listOf(LocalDate.parse("2025-01-01") to LocalDate.parse("2025-12-31"))
        choose("Этот месяц")
        periods shouldBe listOf(LocalDate.parse("2026-12-01") to LocalDate.parse("2026-12-15"))
        choose("Прошлый месяц")
        periods shouldBe listOf(LocalDate.parse("2026-11-01") to LocalDate.parse("2026-11-30"))
        choose("За 30 дней")
        periods shouldBe listOf(LocalDate.parse("2026-11-16") to LocalDate.parse("2026-12-15"))
        choose("За 90 дней")
        periods shouldBe listOf(LocalDate.parse("2026-09-17") to LocalDate.parse("2026-12-15"))
        choose("Вся история")
        periods shouldBe listOf(null to LocalDate.parse("2026-12-15"))

        full.handle("/income 01.02.2020 29.02.2020") shouldContain "SUMMARY 2020-02-01 2020-02-29"
        full.handle("/income 01.01.1969 31.12.1969") shouldBe "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"
        full.handle("/income 01.01.2027 31.01.2027") shouldBe "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"
        full.handle("/income 31.02.2026 01.03.2026") shouldBe "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"
        full.handle("/income 01.01.2026 31.12.2025") shouldBe "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"
        full.handle("/income 01.01.2026 31.12.2026\textra") shouldBe "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"

        val reportButtons = (full.message(2, "/income")!!.markup as Markup.Inline).rows.flatten()
        val gapCallback = reportButtons.single { it.text == "Пробелы в данных" }.data
        (gapCallback.toByteArray().size in 1..64) shouldBe true
        full.callback("report-gaps", gapCallback)!!.invoke()!!.html shouldContain "GAPS"
        val dailyCallback = reportButtons.single { it.text == "По дням" }.data
        (dailyCallback.toByteArray().size in 1..64) shouldBe true
        dailyCallback.startsWith("i1:") shouldBe true

        full.callback("report-view", dailyCallback)!!.invoke()!!.html shouldContain "DAYS"
        val checkPrompt = full.message(3, "/check")!!
        checkPrompt.html shouldContain "операцию"
        val checkAction = (checkPrompt.markup as Markup.Inline).rows.flatten().first().data
        full.callback("report-view-again", dailyCallback)!!.invoke()!!.html shouldContain "DAYS"
        full.callback("active-check", checkAction)!!.invoke()!!.html shouldContain "Введите тикер, например SBER."
        val incomeShortcut = full.message(4, "💰 Доходы")!!
        incomeShortcut.html shouldContain "SUMMARY"
        (incomeShortcut.markup as Markup.Inline).rows.flatten().any { it.text == "По бумагам" } shouldBe true
        full.callback("old-check", checkAction) shouldBe null
        val privateMode = full.message(5, "/income 01.01.2020 31.12.2020", interactive = false)!!
        privateMode.html shouldContain "SUMMARY"
        privateMode.markup shouldBe null
    }

    @Test
    fun `income callbacks cannot reuse expired or evicted report data`() {
        val clock = object : Clock() {
            var time = Instant.parse("2026-03-31T21:05:00Z")
            override fun instant() = time
            override fun getZone(): ZoneId = ZoneOffset.UTC
            override fun withZone(zone: ZoneId) = Clock.fixed(time, zone)
        }
        val full = CommandRouter(portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand({ _, date -> IncomePages { _, _ -> IncomeText(date.toString()) } }, clock) { it.name })
        fun token(): String {
            val reply = full.message(1, "/income")!!
            reply.html shouldBe "2026-04-01"
            return (reply.markup as Markup.Inline).rows.first().first().data
        }
        val first = token()
        repeat(19) { token() }
        val newest = token()
        full.callback("evicted", first) shouldBe null
        val deferred = full.callback("valid", newest)!!
        clock.time = clock.time.plus(Duration.ofMinutes(30))
        deferred() shouldBe null
        full.callback("expired", newest) shouldBe null
    }

    @Test
    fun `income without provider retains old corporate behavior and rejects unsupported syntax`() {
        val full = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            corporate = CorporateCommand { it.name },
        )

        full.handle("/income") shouldBe "INCOME"
        full.handle("/income 2026") shouldBe "Команда /income не принимает аргументы."
        full.handle("/income 01.01.2026") shouldBe "Команда /income не принимает аргументы."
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

    @Test
    fun `details use saved snapshots only and never trigger another live call`() {
        router.handle("/portfolio full") shouldContain "Сохранённые снимки"
        router.callback("a", "n1:portfolio_details")!!.invoke()!!.html shouldContain "Сохранённые снимки"
        router.handle("/portfolio invalid") shouldContain "/portfolio full"
        liveCalls shouldBe 0
    }

    @Test
    fun `evaluation command is private and uses injected report`() {
        val full = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            evaluation = { "EVALUATION" },
        )

        full.handle("/evaluation") shouldBe "EVALUATION"
        full.handle("/evaluation extra") shouldBe "Использование /evaluation"
        full.commands.any { it.command == "evaluation" } shouldBe true
        router.handle("/evaluation") shouldBe "Неизвестная команда. Список команд: /help"
    }

    @Test
    fun `status command is private and uses injected operational report`() {
        val full = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            status = { "STATUS" },
        )

        full.handle("/status") shouldBe "STATUS"
        full.handle("/status extra") shouldBe "Использование /status"
        full.message(1, "/status", false)!!.html shouldBe "Неизвестная команда. Список команд: /help"
    }

    @Test
    fun `review command routes bounded arguments and rejects unsupported ones`() {
        val full = CommandRouter(
            portfolio, MarketCommand({ emptyMarket }, MarketRenderer()), check,
            review = ReviewCommand({ request ->
                request.includeMarketNews shouldBe false
                request.includeCandidates shouldBe false
                request.accountRefs shouldBe setOf("A1")
                PortfolioReviewReport(7L, request.capturedAt, ReviewRunStatus.BLOCKED, ReviewCoverage.UNAVAILABLE)
            }, Clock.fixed(Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC)),
        )

        full.handle("/review no-news no-candidates account A1") shouldContain "Ревью остановлено"
        full.handle("/help") shouldContain "/review latest"
        full.handle("/review latest") shouldContain "ещё не запускалось"
        full.handle("/review unknown") shouldContain "/review [news|no-news]"
        full.message(1, "/review", false)!!.html shouldBe "Неизвестная команда. Список команд: /help"
    }
}
