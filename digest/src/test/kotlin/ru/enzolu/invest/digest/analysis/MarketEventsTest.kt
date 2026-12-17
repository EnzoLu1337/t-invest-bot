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
        articles.drop(2).toSet() shouldBe setOf(2, 3)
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
