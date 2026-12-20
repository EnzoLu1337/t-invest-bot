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
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.matchTitles
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.RateRow
import ru.enzolu.invest.domain.port.RateTable
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.price.PriceBasis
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
                MarketSeries.CNY -> MarketValues("12.0000".toBigDecimal(), "12.3600".toBigDecimal())
                MarketSeries.EUR -> MarketValues("100.0000".toBigDecimal(), "103.0000".toBigDecimal())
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

    private fun input(vararg facts: Fact) = DigestRunFixture().modelEligibleInput.let {
        it.copy(sheet = it.sheet.copy(capturedAt = now, facts = it.sheet.facts + facts))
    }

    private fun fx(code: String, id: String = "F2") = Fact(id, FactMetric.FX,
        FactValue.Decimal("85.12".toBigDecimal(), FactUnit.RUB_PER_UNIT, CurrencyCode(code)),
        FactSource.CBR, day, dimension = code)

    private val key = Fact("F5", FactMetric.KEY_RATE,
        FactValue.Decimal(16.toBigDecimal(), FactUnit.PERCENT), FactSource.CBR, day)

    private fun research(tables: ResearchPages) = ResearchCommand({ error("unexpected reload") },
        clock = Clock.fixed(now, ZoneOffset.UTC), pages = tables, source = source,
        events = ResearchEvents({ emptyList() }, market = store), keySearch = search)

    @Test
    fun `commodity move uses consecutive same contract observations and skips a roll`() {
        val commodities = ru.enzolu.invest.digest.collect.InMemoryCommodityFutures()
        val localStore = inMemoryMarketStore(commodities = commodities)
        commodities.saveAll(listOf(
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", day.plusMonths(1), day.minusDays(1),
                "100".toBigDecimal(), null),
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", day.plusMonths(1), day, "103".toBigDecimal(), null),
        ))

        marketEvents(localStore, now).events shouldBe emptyList()
        commodities.saveAll(listOf(
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", day.plusMonths(1), day, "105".toBigDecimal(), null),
        ))

        val event = marketEvents(localStore, now).events.single()
        event.topic shouldBe Topic.COMMODITY
        event.ticker shouldBe "Brent"
        event.date shouldBe day
        (event.evidence as CommodityChange).change shouldBe "0.05".toBigDecimal()

        commodities.saveAll(listOf(
            CommodityFuture(CommodityFutureKind.BRENT, "BRG7", day.plusMonths(1), day, "106".toBigDecimal(), null),
        ))
        marketEvents(localStore, now).events shouldBe emptyList()
    }

    @Test
    fun `commodity event matches same day commodity headline`() {
        val commodities = ru.enzolu.invest.digest.collect.InMemoryCommodityFutures()
        val localStore = inMemoryMarketStore(commodities = commodities)
        commodities.saveAll(listOf(
            CommodityFuture(CommodityFutureKind.GOLD, "GDH7", day.plusMonths(3), day.minusDays(1),
                "3700".toBigDecimal(), null),
            CommodityFuture(CommodityFutureKind.GOLD, "GDH7", day.plusMonths(3), day, "3780".toBigDecimal(), null),
        ))
        val event = marketEvents(localStore, now).events.single()
        val headline = Headline(88, "Gold вырос на фоне спроса", now)

        matchTitles(EventScan(listOf(event), false), mapOf(headline to emptySet()), now)[event]?.id shouldBe 88
    }

    @Test
    fun `EUR move uses official adjacent fixings and matches same day headline`() {
        store.fxRates.saveAll(listOf(
            OfficialFx(day.minusDays(3), CurrencyCode("EUR"), 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode("EUR"), 103.toBigDecimal()),
        ))

        val event = marketEvents(store, now).events.single()
        event.topic shouldBe Topic.EUR
        event.ticker shouldBe "EUR/RUB"
        (event.evidence as MarketChange).change shouldBe Ratio.ofPercent("3")
        val headline = Headline(89, "Евро вырос к рублю", now)
        matchTitles(EventScan(listOf(event), false), mapOf(headline to emptySet()), now)[event]?.id shouldBe 89
    }

    @Test
    fun `index marker checks the exact stored close even if the percent move matches`() {
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103")))
        val close = Fact("F2", FactMetric.INDEX_CLOSE, FactValue.Decimal(103.toBigDecimal(), FactUnit.POINTS),
            FactSource.MOEX_ISS, day, dimension = "IMOEX", priceBasis = PriceBasis.MAIN_SESSION_CLOSE)
        val disputed = research(pages).digest(input(close))
        disputed.modelRequest()!!.facts.map { it.id } shouldBe listOf("F1")
        disputed.research.lines.joinToString("\n") shouldContain "IMOEX · расхождение"
        val matched = research(object : ResearchPages by pages {
            override fun observations(window: MarketWindow) = MarketValues(100.toBigDecimal(), 103.toBigDecimal())
        }).digest(input(close))
        matched.modelRequest()!!.rechecked shouldBe setOf("F2")
        matched.copy(sheet = input(close.copy(date = day.minusDays(1))).sheet).modelRequest()!!.rechecked shouldBe emptySet()
    }

    @Test
    fun `USD conflict with direct CBR history overrides matching daily tables`() {
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 80.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, "85.12".toBigDecimal())))
        val bot = research(object : ResearchPages by pages {
            override fun rates(source: RateSource) = RateTable(FetchedPage(source.url, "USD 85,12", now),
                day, listOf(RateRow("USD", "85,12", "USD 85,12")))
        })
        val result = bot.digest(input(fx("USD")))
        result.modelRequest()!!.facts.map { it.id } shouldBe listOf("F1")
        result.research.lines.joinToString("\n") shouldContain "USD · расхождение"
        requests.map { it.series } shouldBe listOf(MarketSeries.USD)
    }

    @Test
    fun `digest verifies each currency separately against primary quotes and excludes conflicts and their dates`() {
        val reads = mutableListOf<RateSource>()
        val bot = research(object : ResearchPages by pages {
            override fun rates(source: RateSource): RateTable {
                reads += source
                val rows = listOf("USD", "EUR", "CNY").map { code ->
                    val raw = if (code == "EUR" && source == RateSource.FINMARKET) "85,13" else "85,1200"
                    RateRow(code, raw, "$code $raw")
                }
                return RateTable(FetchedPage(source.url, rows.joinToString { it.quote }, now), day, rows)
            }
            override fun keyTable() = FetchedPage(KEY_TABLE, "08.12.2026 16,00", now)
        })
        val date = Fact("F6", FactMetric.EFFECTIVE_DATE, FactValue.Day(day), FactSource.CBR, day, dimension = "EUR")
        val original = input(fx("USD"), fx("EUR", "F3"), fx("CNY", "F4"), key, date)
        val checked = bot.digest(original)
        checked.sheet shouldBe original.sheet
        val request = checked.modelRequest()!!
        request.rechecked shouldBe setOf("F2", "F4", "F5")
        request.facts.map { it.id } shouldBe listOf("F1", "F2", "F4", "F5")
        original.modelRequest()!!.facts.size shouldBe 6
        checked.research.lines.joinToString("\n") shouldContain "EUR · расхождение"
        reads shouldBe RateSource.entries.toList()
        modelCalls shouldBe 0
    }

    @Test
    fun `unavailable stale wrong date or unquoted rows never verify stored observations`() {
        val bot = research(object : ResearchPages by pages {
            override fun keyTable() = FetchedPage(KEY_TABLE, "07.12.2026 16,00", now)
            override fun rates(source: RateSource): RateTable {
                val rows = listOf(RateRow("USD", "85,12", "USD 85,12"))
                val text = if (source == RateSource.CBR) "different" else rows.single().quote
                return RateTable(FetchedPage(source.url, text, now), day, rows)
            }
        })
        val checked = bot.digest(input(fx("USD"), key))
        checked.modelRequest()!!.facts.map { it.id } shouldBe listOf("F1")
        checked.modelRequest()!!.rechecked shouldBe emptySet()
        val old = research(object : ResearchPages by pages {
            override fun keyTable(): Nothing = throw AssertionError("archived rate lookup")
            override fun rates(source: RateSource): Nothing = throw AssertionError("archived FX lookup")
        }).digest(input(key.copy(date = day.minusDays(3)), fx("USD").copy(date = day.minusDays(3))))
        old.modelRequest()!!.facts.map { it.id } shouldBe listOf("F1")
    }

    @Test
    fun `same day rate move reuses the CBR pair without a second table read`() {
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        var calls = 0
        val bot = research(object : ResearchPages by pages {
            override fun keyTable(): Nothing = throw AssertionError("repeated table lookup")
            override fun observations(window: MarketWindow): MarketValues {
                calls++
                return MarketValues(17.toBigDecimal(), 16.toBigDecimal())
            }
        })
        bot.digest(input(key)).modelRequest()!!.rechecked shouldBe setOf("F5")
        calls shouldBe 1
    }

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
        val html = bot.digest(input()).research.lines.joinToString("\n")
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
        val lines = bot.digest(input()).research.lines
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
        val html = bot.digest(input()).research.lines.joinToString("\n")
        html shouldContain "Лента Мосбиржи недоступна"
        html shouldContain "Лента Банка России недоступна"
        html shouldNotContain "совпадений нет"
        html shouldNotContain "private"
    }

    @Test
    fun `a failed primary check still leaves the next page for the leading event before lower priority checks`() {
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(1), 17.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        store.bars.saveAll(listOf(bar("IMOEX", -1, "100"), bar("IMOEX", 0, "103")))
        val report = withCbr(CbrEvents { NewsPage(emptyList(), false) }).report(ResearchBudget(maxPages = 4))
        requests.size shouldBe 0
        articles.size shouldBe 0
        val html = report.eventReview!!.value
        requests.map { it.series } shouldBe listOf(MarketSeries.KEY_RATE)
        articles shouldBe listOf(5)
        html shouldContain "Не удалось сверить"
        html shouldContain "Лимит"
        html shouldContain "Сообщение"
        modelCalls shouldBe 0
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
            OfficialFx(day, CurrencyCode.USD, 98.toBigDecimal()),
            OfficialFx(day.minusDays(1), CurrencyCode.CNY, 12.toBigDecimal()),
            OfficialFx(day, CurrencyCode.CNY, 12.toBigDecimal()),
            OfficialFx(day.minusDays(1), CurrencyCode("EUR"), 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode("EUR"), 100.toBigDecimal())))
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
    fun `CNY fixing is tracked as a separate exchange event`() {
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.CNY, 12.toBigDecimal()),
            OfficialFx(day, CurrencyCode.CNY, "12.36".toBigDecimal())))
        command.events() shouldContain "CNY/RUB ЦБ · +3,00 %"
        requests.single() shouldBe MarketWindow(MarketSeries.CNY, day.minusDays(3), day)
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
