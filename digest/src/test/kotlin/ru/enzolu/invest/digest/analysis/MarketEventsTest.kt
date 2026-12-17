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
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.Publication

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
    private val command = ResearchCommand({ emptyList() }, clock = Clock.fixed(now, ZoneOffset.UTC),
        events = ResearchEvents({ emptyList() }, market = store), source = source)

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
        articles.first() shouldBe 5
        articles.size shouldBe 2
        val review = command.report().eventReview!!
        store.bars.saveAll(listOf(bar("IMOEX", 0, "100")))
        review.value shouldContain "IMOEX · +3,00 %"
        feeds shouldBe 2
        articles.drop(2).toSet() shouldBe setOf(2, 3)
    }

    @Test
    fun `Tuesday USD compares with the Saturday fixing and uses a same-date headline`() {
        store.fxRates.saveAll(listOf(OfficialFx(day.minusDays(3), CurrencyCode.USD, 100.toBigDecimal()),
            OfficialFx(day, CurrencyCode.USD, 103.toBigDecimal())))
        command.events() shouldContain "USD/RUB ЦБ · +3,00 %"
        articles shouldBe listOf(2)
    }

    @Test
    fun `Friday to Monday key rate change remains visible Tuesday with a stable daily value`() {
        store.keyRates.saveAll(listOf(KeyRate(day.minusDays(4), 17.toBigDecimal()),
            KeyRate(day.minusDays(1), 16.toBigDecimal()), KeyRate(day, 16.toBigDecimal())))
        command.events() shouldContain "Ключевая ставка ЦБ · 17 % → 16 % 07.12.2026"
        articles shouldBe emptyList()
    }
}
