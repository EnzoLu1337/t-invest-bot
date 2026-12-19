package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.collect.inMemoryMarketStore
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.KeyRateSearch
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages

class MarketEventsTest {
    private val now = Instant.parse("2026-12-08T16:05:00Z")
    private val day = LocalDate.parse("2026-12-08")
    private val store = inMemoryMarketStore()
    private var feeds = 0
    private val articles = mutableListOf<Int>()
    private val source = object : NewsSource {
        override fun headlines(): NewsPage {
            feeds++
            return NewsPage(listOf("RGBITR", "Доллар США", "Индекс МосБиржи", "RGBI", "Ключевая ставка Банка России")
                .mapIndexed { i, title -> Headline(i + 1, title, now) } +
                Headline(6, "IMOEX", now.minusSeconds(86400)), false)
        }
        override fun article(expected: Headline): Publication {
            articles += expected.id
            return Publication("Сообщение", now)
        }
    }
    private val requests = mutableListOf<MarketWindow>()
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = null
        override fun mirror(item: Headline) = null
        override fun observations(window: MarketWindow): MarketValues? {
            requests += window
            return when (window.series) {
                MarketSeries.KEY_RATE -> throw java.io.IOException("private failure")
                MarketSeries.IMOEX -> MarketValues("200".toBigDecimal(), "206".toBigDecimal())
                MarketSeries.USD -> MarketValues("100.0000".toBigDecimal(), "103.0000".toBigDecimal())
                MarketSeries.RGBI -> null
            }
        }
    }
    private var modelCalls = 0
    private val search = object : KeyRateSearch {
        override fun findTable() = false.also { modelCalls++ }
        override fun extract(text: String): Nothing? { modelCalls++; return null }
    }
    private val command = ResearchCommand({ emptyList() }, clock = Clock.fixed(now, ZoneOffset.UTC),
        events = ResearchEvents({ emptyList() }, market = store), source = source, pages = pages, keySearch = search)

    private fun withCbr(feed: CbrEvents, moex: NewsSource = source) = ResearchCommand(
        { emptyList() }, clock = Clock.fixed(now, ZoneOffset.UTC), cbr = feed,
        events = ResearchEvents({ emptyList() }, market = store), source = moex, pages = pages, keySearch = search)

    @Test
    fun `digest uses captured inputs and verifies only priority events without model or portfolio reload`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "98")))
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        var calls = 0
        val mirrors = mutableListOf<Int>()
        val bot = ResearchCommand({ throw AssertionError("portfolio reloaded") }, clock = Clock.fixed(now.plusSeconds(5), ZoneOffset.UTC),
            cbr = CbrEvents {
                calls++
                it shouldBe now
                NewsPage(listOf(Headline(5, "Ключевая ставка & <Банк>", now)), false)
            }, events = ResearchEvents({ emptyList() }, market = store), source = source,
            pages = object : ResearchPages by pages {
                override fun mirror(item: Headline): FetchedPage {
                    mirrors += item.id
                    return FetchedPage("https://www.moex.com/n${item.id}", if (item.id == 5) "Другой текст" else "Сообщение", now)
                }
            }, keySearch = search)
        val html = bot.digest(emptyList(), now).joinToString("\n")
        html shouldContain "Ключевая ставка &amp; &lt;Банк&gt;"
        html shouldContain "https://www.moex.com/n5"
        html shouldContain "https://www.cbr.ru/press/event/?id=5"
        html shouldContain "Расхождение между ISS и сайтом Мосбиржи"
        html shouldContain "Цитата совпадает"
        html shouldContain "Не удалось сверить"
        html shouldContain "Значения расходятся"
        html shouldNotContain "private failure"
        html shouldNotContain "Другой текст"
        html shouldNotContain "Цитата из публикации"
        articles shouldBe listOf(5, 3)
        mirrors shouldBe articles
        requests.map { it.series } shouldBe listOf(MarketSeries.KEY_RATE, MarketSeries.IMOEX)
        feeds shouldBe 1
        calls shouldBe 1
        modelCalls shouldBe 0
    }

    @Test
    fun `digest without triggers scans both feeds once for distinct recent themes only`() {
        val bot = withCbr(CbrEvents {
            NewsPage(listOf(Headline(7, "Фондовый рынок & <ЦБ>", now), Headline(9, "Санкции", now.plusSeconds(1))), false)
        }, NewsSource {
            NewsPage(listOf(Headline(7, "Фондовый рынок вчера", now.minusSeconds(86400)),
                Headline(8, "Бюджет РФ " + "&".repeat(5000), now),
                Headline(9, "Геополитика", now.minusSeconds(259200))), false)
        })
        val lines = bot.digest(emptyList(), now)
        val html = lines.joinToString("\n")
        html shouldContain "Фондовый рынок &amp; &lt;ЦБ&gt;"
        html shouldContain "https://www.moex.com/n8"
        html shouldNotContain "вчера"
        html shouldNotContain "Санкции"
        html shouldNotContain "Геополитика"
        lines.all { it.length <= 4096 && '\n' !in it } shouldBe true
        requests.size shouldBe 0
        modelCalls shouldBe 0
    }

    @Test
    fun `digest reports both unavailable feeds without claiming that no publications exist`() {
        val bot = withCbr(CbrEvents { error("private") }, NewsSource { error("private") })
        val html = bot.digest(emptyList(), now).joinToString("\n")
        html shouldContain "Лента Мосбиржи недоступна"
        html shouldContain "Лента Банка России недоступна"
        html shouldNotContain "совпадений нет"
        html shouldNotContain "private"
    }

    @Test
    fun `deferred checks share the feed page budget even when one feed fails`() {
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        var calls = 0
        val bot = withCbr(CbrEvents { calls++; error("offline") })
        val report = bot.report(ResearchBudget(maxPages = 3))
        feeds shouldBe 1
        calls shouldBe 1
        val events = report.eventReview!!.value
        requests.map { it.series } shouldBe listOf(MarketSeries.KEY_RATE)
        articles.size shouldBe 0
        events shouldContain "Лимит"
        events shouldNotContain "offline"
        report.macroReview!!.value shouldContain "Лимит"
        bot.report().eventReview!!.value shouldContain "Сообщение"
        articles shouldBe listOf(5)
    }

    @Test
    fun `CBR and MOEX articles with equal ids stay independent and the button reuses ranked titles`() {
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        var calls = 0
        val bot = withCbr(CbrEvents {
            calls++
            it shouldBe now
            NewsPage(listOf(Headline(1, "Обзор", now), Headline(2, "Объявление", now),
                Headline(3, "Данные", now), Headline(5, "Ключевая ставка & <Банк>", now.minusSeconds(60))), false)
        })
        val result = bot.events()
        result shouldContain "публикация 1"
        result shouldContain "ЦБ 1"
        result shouldContain "08.12.2026 19:04 МСК"
        result shouldContain "https://www.cbr.ru/press/event/?id=5"
        result shouldContain "Ключевая ставка &amp; &lt;Банк&gt;"
        result shouldContain "Совпадение заголовка"
        articles shouldBe listOf(5)
        val report = bot.report()
        report.html shouldContain "Ключевая ставка &amp; &lt;Банк&gt;"
        report.items.map { it.id } shouldBe listOf(5, 1, 2)
        val review = report.eventReview!!
        val saved = review.value
        saved shouldContain "https://www.cbr.ru/press/event/?id=5"
        saved shouldNotContain "совпадений нет"
        saved shouldContain "Публикация 1"
        review.value shouldBe saved
        calls shouldBe 2
        feeds shouldBe 2
        articles shouldBe listOf(5, 5)
        modelCalls shouldBe 0
    }

    @Test
    fun `CBR survives MOEX outage and rejects wrong dates false topics and future titles`() {
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 103.toBigDecimal())))
        val result = withCbr(CbrEvents {
            NewsPage(listOf(Headline(1, "Доллар США", now.plusSeconds(1)),
                Headline(2, "Доллар США", Instant.parse("2026-12-07T20:59:59Z")),
                Headline(3, "USD/RUBB", now),
                Headline(4, "USD/RUB", Instant.parse("2026-12-07T21:00:00Z"))), true)
        }, NewsSource { error("private") }).events()
        result shouldContain "Лента Мосбиржи недоступна"
        result shouldContain "Лента Банка России недоступна или неполна"
        result shouldContain "https://www.cbr.ru/press/event/?id=4"
        result.split("press/event/").size shouldBe 2
        result shouldContain "Значения совпали"
        result shouldNotContain "private"
        result shouldNotContain "совпадений нет"
    }

    @Test
    fun `no CBR read without events and CBR failure does not consume any MOEX checks`() {
        var attempts = 0
        val bot = withCbr(CbrEvents { attempts++; error("private") })
        bot.events() shouldContain "Нет событий"
        attempts shouldBe 0
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "98")))
        val result = bot.events()
        result shouldContain "Лента Банка России недоступна"
        result shouldNotContain "private"
        attempts shouldBe 1
        articles.toSet() shouldBe setOf(3, 4)
    }

    @Test
    fun `CBR link budget prioritizes key rate and counts a shared title only once`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "98")))
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 103.toBigDecimal())))
        fun review(vararg titles: String) = withCbr(CbrEvents {
            NewsPage(titles.mapIndexed { i, t -> Headline(i + 1, t, now) }, false)
        }).events()
        val result = review("USD/RUB", "RGBI", "IMOEX", "Ключевая ставка")
        result.split("press/event/").size shouldBe 4
        result.substringAfter("<b>ЦБ 1</b>").substringBefore("<b>ЦБ 2</b>") shouldContain "press/event/?id=4"
        val shared = review("Ключевая ставка и USD/RUB")
        shared.split("press/event/").size shouldBe 2
        shared.split("ЦБ 1").size shouldBe 4
    }

    @Test
    fun `event button cannot expand the three CBR titles displayed by news`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "98")))
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 103.toBigDecimal())))
        val report = withCbr(CbrEvents {
            NewsPage(listOf("RGBI", "IMOEX", "USD/RUB", "Ключевая ставка")
                .mapIndexed { i, t -> Headline(i + 1, t, now) }, false)
        }).report()
        val review = report.eventReview!!.value
        fun ids(text: String) = Regex("""press/event/\?id=(\d+)""").findAll(text).map { it.groupValues[1] }.toSet()
        ids(report.html).size shouldBe 3
        ids(review) shouldBe ids(report.html)
    }

    private fun bar(code: String, offset: Long, value: String, unit: QuoteUnit = QuoteUnit.POINTS) =
        DailyBar(code, "SNDX", day.plusDays(offset), value.toBigDecimal(), unit, null)

    @Test
    fun `strict thresholds and unchanged key rate skip the feed`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "102"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "99")))
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(1), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 98.toBigDecimal())))
        store.keyRates.saveAll(listOf(KeyRate(day, 17.toBigDecimal()), KeyRate(day.minusDays(1), 17.toBigDecimal())))
        val reply = command.events()
        reply shouldContain "Нет событий"
        reply shouldNotContain "Проверка неполная"
        requests.size shouldBe 0
        feeds shouldBe 0
    }

    @Test
    fun `unsuitable index evidence and missing central bank dates never span gaps`() {
        store.bars.saveAll(listOf(bar("IMOEX", -2, "100"), bar("IMOEX", 0, "120"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "90", QuoteUnit.CURRENCY)))
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(4), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 80.toBigDecimal())))
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(4), 17.toBigDecimal()), KeyRate(day, 14.toBigDecimal())))
        val result = command.events()
        result shouldContain "Проверка неполная"
        result shouldContain "Нет сопоставимых данных"
        result shouldContain "USD/RUB"
        requests.size shouldBe 0
        feeds shouldBe 0
    }

    @Test
    fun `key rate gets priority and event button retains the original market observations`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103"),
            bar("RGBI", -1, "100"), bar("RGBI", 0, "98")))
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(1), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 97.toBigDecimal())))
        val reply = command.events()
        reply shouldContain "USD/RUB ЦБ · -3,00 %"
        reply shouldContain "IMOEX · +3,00 %"
        reply shouldContain "RGBI · -2,00 %"
        requests.map { it.series } shouldBe listOf(MarketSeries.KEY_RATE, MarketSeries.USD)
        reply shouldContain "Не удалось сверить"
        reply shouldNotContain "private failure"
        reply shouldContain "Значения расходятся"
        reply shouldContain "100 → 97"
        reply shouldContain "100 → 103"
        reply shouldContain "Лимит сверок"
        articles.first() shouldBe 5
        articles.size shouldBe 2
        val review = command.report().eventReview!!
        requests.size shouldBe 2
        store.bars.saveAll(listOf(bar("IMOEX", 0, "100")))
        review.value shouldContain "IMOEX · +3,00 %"
        review.value shouldContain "100 → 97"
        requests.size shouldBe 4
        modelCalls shouldBe 0
        feeds shouldBe 2
        articles.drop(2) shouldBe listOf(5, 2)
    }

    @Test
    fun `Tuesday USD compares with the Saturday fixing and uses a same-date headline`() {
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 103.toBigDecimal())))
        command.events() shouldContain "USD/RUB ЦБ · +3,00 %"
        requests.single() shouldBe MarketWindow(MarketSeries.USD, day.minusDays(3), day)
        articles shouldBe listOf(2)
    }

    @Test
    fun `Friday to Monday key rate change remains visible Tuesday with a stable daily value`() {
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(4), 17.toBigDecimal()),
            KeyRate(day.minusDays(1), 16.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        command.events() shouldContain "Ключевая ставка ЦБ · 17 % → 16 % 07.12.2026"
        requests.single() shouldBe MarketWindow(MarketSeries.KEY_RATE, day.minusDays(4), day.minusDays(1))
        articles shouldBe emptyList()
    }

    @Test
    fun `primary data survives a headline outage and missing values stay unknown`() {
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 103.toBigDecimal())))
        store.bars.saveAll(listOf(bar("RGBI", -1, "100"), bar("RGBI", 0, "98")))
        val reply = ResearchCommand({ emptyList() }, clock = Clock.fixed(now, ZoneOffset.UTC),
            events = ResearchEvents({ emptyList() }, market = store), source = NewsSource { error("offline") },
            pages = pages).events()
        reply shouldContain "Лента Мосбиржи недоступна"
        reply shouldContain "Значения совпали"
        reply shouldContain "Не удалось сверить"
        reply shouldContain "05.12.2026"
        reply shouldContain "&amp;VAL_NM_RQ=R01235"
        reply shouldNotContain "Значения расходятся"
    }

    @Test
    fun `identical percentages with different closes disagree even after saved data changes`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103")))
        val review = command.report().eventReview!!
        requests.size shouldBe 0
        store.bars.saveAll(listOf(bar("IMOEX", -1, "200"), bar("IMOEX", 0, "206")))
        review.value shouldContain "Значения расходятся"
        review.value shouldContain "100 → 103 п."
        review.value shouldContain "200 → 206 п."
        requests.size shouldBe 1
        command.events() shouldContain "Значения совпали"
        requests.size shouldBe 2
    }
}
