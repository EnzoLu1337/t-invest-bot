package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.InterfaxArticle
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages

class MacroNewsTest {
    private val now = Instant.parse("2026-12-18T21:05:00Z")
    private val headline = Headline(1, "Рынок акций <РФ>", now)
    private val calls = mutableListOf<Int>()
    private var index = listOf(headline, headline, headline.copy(id = 2), headline.copy(id = 3))
    private var load: (Int) -> InterfaxArticle? = { article(headline.copy(id = it)) }
    private fun article(item: Headline) = InterfaxArticle(item,
        FetchedPage("https://www.interfax.ru/business/${item.id}", "Текст <цитаты> & факт", now))
    private val lead = "Москва. 19 декабря. INTERFAX.RU - Рынок снизился после ожидаемого решения Банка России сохранить ключевую ставку на уровне 14% годовых."
    private val release = FetchedPage(KEY_DECISION,
        "Совет директоров Банка России 19 декабря 2026 года принял решение сохранить ключевую ставку на уровне 14,00% годовых.", now)
    private var decision: () -> FetchedPage? = { release }
    private var reads = 0
    private val windows = mutableListOf<MarketWindow>()
    private var prices: MarketValues? = MarketValues("2196.08".toBigDecimal(), "2176.04".toBigDecimal())
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = error("rates")
        override fun mirror(item: Headline) = error("mirror")
        override fun observations(window: MarketWindow): MarketValues? {
            windows += window
            return prices
        }
        override fun interfaxIndex() = index
        override fun keyDecision(): FetchedPage? {
            reads++
            return decision()
        }
        override fun interfaxArticle(id: Int) = load(id).also { calls += id }
    }
    private fun report(search: (() -> List<Int>?)? = null) =
        macroNews(pages, Clock.fixed(now, ZoneOffset.UTC), search)

    private val friday = headline.copy(publishedAt = Instant.parse("2026-12-18T16:16:00Z"))
    private val session = "По итогам основной сессии в пятницу индекс МосБиржи составил 2176,36 пункта (-1%), индекс РТС - 821,61 пункта (-1,2%)."
    private val window = MarketWindow(MarketSeries.IMOEX, LocalDate.parse("2026-12-17"), LocalDate.parse("2026-12-18"))

    private fun marketArticle(text: String, item: Headline = friday) {
        index = listOf(item)
        val row = article(item)
        load = { row.copy(page = row.page.copy(text = text)) }
    }

    @Test
    fun `main session checks points and rounded change independently with exact trading dates`() {
        marketArticle("Москва. 18 декабря. INTERFAX.RU - Обзор.\n$session")
        val html = report()
        html shouldContain "Расхождение по IMOEX"
        html shouldContain "2176,36"
        html shouldContain "2176,04"
        html shouldContain "Изменение совпадает"
        html shouldContain "-0,91%"
        html shouldContain "18.12.2026"
        html shouldContain "SNDX/securities/IMOEX.json"
        html shouldContain "&amp;till=2026-12-18"
        windows shouldBe listOf(window)
        calls shouldBe listOf(1)
        reads shouldBe 0
        marketArticle(session.replace("2176,36", "2176,04").replace("-1%", "+1%"))
        val mismatch = report()
        mismatch shouldContain "Закрытие IMOEX совпадает"
        mismatch shouldContain "Расхождение по изменению"
    }

    @Test
    fun `ambiguous intraday or wrong weekday reports cannot verify closing figures`() {
        for (text in listOf(session.replace("пятницу", "среду"), session.replace("основной", "вечерней"),
            session.replace("МосБиржи", "РТС"), session.replace("пункта", "рубля"), "$session\n$session",
            "Прогноз. $session", session.replace("2176,36", "2176"))) {
            marketArticle(text)
            report() shouldNotContain "совпадает"
        }
        marketArticle(session, friday.copy(publishedAt = Instant.parse("2026-12-18T15:59:59Z")))
        report() shouldNotContain "совпадает"
        windows.size shouldBe 0
    }

    @Test
    fun `digest missing observations do not invalidate article or retry a failed lookup`() {
        marketArticle("Обзор.\n$session")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val checks = DigestMarketChecks(pages, clock)
        prices = null
        checks.observations(window)
        val html = macroNews(checks, clock, null, ResearchBudget(3, 0), now)
        html shouldContain "business/1"
        html shouldContain "IMOEX сверить не удалось"
        windows shouldBe listOf(window)
    }

    @Test
    fun `explicit index mode reserves ISS while digest can reuse a previous pair alongside the rate`() {
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        marketArticle(lead.replace("19 декабря", "18 декабря") + "\n$session")
        decision = { release.copy(text = release.text.replace("19 декабря", "18 декабря")) }
        macroNews(pages, clock, null, indexOnly = true) shouldContain "Расхождение по IMOEX"
        reads shouldBe 0
        windows shouldBe listOf(window)
        val checks = DigestMarketChecks(pages, clock)
        val direct = macroNews(checks, clock, null, ResearchBudget(3, 0), now)
        direct shouldContain "Ставка и действие совпадают"
        direct shouldNotContain "Расхождение по IMOEX"
        windows shouldBe listOf(window)
        checks.observations(window)
        val cached = macroNews(checks, clock, null, ResearchBudget(3, 0), now)
        cached shouldContain "Ставка и действие совпадают"
        cached shouldContain "Расхождение по IMOEX"
        windows shouldBe listOf(window, window)
        reads shouldBe 2
    }

    @Test
    fun `rate action and decimal value compared to same day primary release within three pages`() {
        load = { article(headline).copy(page = article(headline).page.copy(text = lead)) }
        val html = report()
        html shouldContain "Ставка и действие совпадают"
        html shouldContain "14,00%"
        html shouldContain KEY_DECISION
        html shouldNotContain "один источник"
        calls shouldBe listOf(1)
        reads shouldBe 1
        for (different in listOf(lead.replace("14%", "14,01%"),
            lead.replace("сохранить", "повысить").replace("на уровне", "до"))) {
            load = { article(headline).copy(page = article(headline).page.copy(text = different)) }
            report() shouldContain "Расхождение"
        }
    }

    @Test
    fun `other dates invalid releases and outages never certify the article`() {
        load = { article(headline).copy(page = article(headline).page.copy(text = lead)) }
        for (invalid in listOf(release.copy(url = "https://cbr.ru.fake/"),
            release.copy(text = release.text.replace("19 декабря", "18 декабря")),
            release.copy(text = release.text.replace("19 декабря", "20 декабря")),
            release.copy(fetchedAt = now.plusSeconds(1)), release.copy(text = "14%"), null)) {
            decision = { invalid }
            val html = report()
            html shouldNotContain "совпадают"
            html shouldNotContain "Расхождение"
            html shouldContain "Ставку сверить не удалось"
            html shouldContain "business/1"
        }
        decision = { error("private") }
        report() shouldNotContain "private"
    }

    @Test
    fun `speculation or multiple decisions cannot trigger corroboration`() {
        for (text in listOf(lead.replace("после", "в ожидании"), "$lead $lead", lead.replace("14%", "140%"))) {
            load = { article(headline.copy(id = it)).let { row -> row.copy(page = row.page.copy(text = text)) } }
            report() shouldNotContain "совпадают"
        }
        reads shouldBe 0
    }

    @Test
    fun `digest respects admission cutoff and remaining pages and shows both conflicting values`() {
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        fun digest(pagesLeft: Int, at: Instant) = macroNews(pages, clock, null, ResearchBudget(pagesLeft, 0), at)
        load = { article(headline).copy(page = article(headline).page.copy(text = lead.replace("14%", "15%"))) }
        digest(0, now) shouldContain "лимит"
        digest(3, now.minusSeconds(1)) shouldBe ""
        calls.size shouldBe 0
        digest(2, now) shouldContain "Ставку сверить не удалось"
        reads shouldBe 0
        val conflict = digest(3, now)
        conflict shouldContain "Интерфакс · сохранить · 15%"
        conflict shouldContain "14,00%"
        reads shouldBe 1
    }

    @Test
    fun `one listing plus two distinct articles and escaped dated quotes from one publisher`() {
        val html = report()
        calls shouldBe listOf(1, 2)
        html shouldContain "Рынок акций &lt;РФ&gt;"
        html shouldContain "Текст &lt;цитаты&gt; &amp; факт"
        html shouldContain "19.12.2026 00:05"
        html shouldContain "https://www.interfax.ru/business/1"
        html shouldContain "один источник"
    }

    @Test
    fun `mismatched listing or page and stale future or unrelated discovery never reach output`() {
        for (invalid in listOf(
            article(headline.copy(title = "Рынок акций другой")),
            article(headline.copy(publishedAt = now.minusSeconds(60))),
            article(headline).copy(page = FetchedPage("https://www.interfax.ru/business/4", "wrong", now)),
        )) {
            index = listOf(headline)
            load = { invalid }
            report() shouldNotContain "href"
        }
        index = emptyList()
        for (item in listOf(headline.copy(publishedAt = now.minusSeconds(48 * 3600 + 600)),
            headline.copy(publishedAt = now.plusSeconds(1)), headline.copy(title = "Спорт"))) {
            load = { article(item) }
            report { listOf(1) } shouldNotContain "href"
        }
    }

    @Test
    fun `discovery shares page cap and failure never leaks or prevents direct reads`() {
        val result = report { listOf(7, 7, 8, 9) }
        calls shouldBe listOf(7, 1)
        result shouldContain "business/7"
        calls.clear()
        load = { if (it == 1) error("private") else article(headline.copy(id = it)) }
        val fallback = report { error("private") }
        fallback shouldNotContain "private"
        fallback shouldContain "business/2"
        fallback shouldContain "недоступен"
    }
}
