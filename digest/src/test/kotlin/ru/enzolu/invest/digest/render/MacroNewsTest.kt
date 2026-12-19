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
import ru.enzolu.invest.domain.port.RateRow
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.RateTable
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
    private val fxHeadline = headline.copy(title = "Рубль в пятницу почти не изменился к юаню",
        publishedAt = Instant.parse("2026-12-18T16:26:00Z"))
    private val fixing = "ЦБ РФ поднял официальный курс доллара с 19 декабря на 16,06 копейки, до 83,4458 руб./\$1, " +
        "и увеличил курс евро на 23,03 копейки, до 89,3788 руб./EUR1."
    private val fxRows = listOf("USD" to "83,4458", "EUR" to "89,3788", "CNY" to "12,3702")
        .map { (code, raw) -> RateRow(code, raw, "$code 1 $raw") }
    private val official = RateTable(FetchedPage(RateSource.CBR.url, fxRows.joinToString(" ") { it.quote }, now),
        LocalDate.parse("2026-12-19"), fxRows)
    private var fxTable: RateTable? = official
    private val rateReads = mutableListOf<RateSource>()
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = fxTable.also { rateReads += source }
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
    fun `official USD and EUR target rates share a dated CBR lookup and ignore the live yuan quote`() {
        marketArticle("Курс юаня в 19:00 составил 12,396 руб.\n$fixing", fxHeadline)
        val html = report()
        html shouldContain "Курсы ЦБ с 19.12.2026"
        html shouldContain RateSource.CBR.url
        html shouldContain "USD · 83,4458 ₽ · совпадает"
        html shouldContain "EUR · 89,3788 ₽ · совпадает"
        html shouldNotContain "CNY ·"
        rateReads shouldBe listOf(RateSource.CBR)
        calls shouldBe listOf(1)
        marketArticle(fixing.replace("83,4458", "83,4459"), fxHeadline)
        val conflict = report()
        conflict shouldContain "USD · расхождение"
        conflict shouldContain "83,4459"
        conflict shouldContain "83,4458"
        conflict shouldContain "EUR · 89,3788 ₽ · совпадает"
    }

    @Test
    fun `focused FX skips newer equity news and labels next year rates before they take effect`() {
        val at = Instant.parse("2026-12-31T16:30:00Z")
        val item = fxHeadline.copy(publishedAt = at.minusSeconds(1))
        index = listOf(headline.copy(id = 2, publishedAt = at), item)
        load = { InterfaxArticle(item, article(item).page.copy(fetchedAt = at, text = fixing.replace("19 декабря", "1 января"))) }
        fxTable = official.copy(date = LocalDate.parse("2027-01-01"), page = official.page.copy(fetchedAt = at))
        val clock = Clock.fixed(at, ZoneOffset.UTC)
        val html = macroNews(pages, clock, null, mode = WebMode.FX)
        html shouldContain "Курсы ЦБ с 01.01.2027"
        html shouldContain "ещё не действуют"
        html shouldContain "USD · 83,4458 ₽ · совпадает"
        calls shouldBe listOf(1)
        rateReads shouldBe listOf(RateSource.CBR)
        macroNews(pages, clock, null, ResearchBudget(2, 0), mode = WebMode.FX) shouldContain "USD · нет данных"
        rateReads shouldBe listOf(RateSource.CBR)
    }

    @Test
    fun `dates units unique rows and quoted values must agree before matching`() {
        marketArticle("Рубль.\n$fixing", fxHeadline)
        for (invalid in listOf(official.copy(date = official.date.minusDays(1)),
            official.copy(page = official.page.copy(url = RateSource.FINMARKET.url)),
            official.copy(page = official.page.copy(fetchedAt = now.plusSeconds(1))),
            official.copy(rows = fxRows + fxRows.first()), official.copy(page = official.page.copy(text = "missing")), null)) {
            fxTable = invalid
            val html = report()
            html shouldNotContain "USD · 83,4458 ₽ · совпадает"
            html shouldNotContain "USD · расхождение"
            html shouldContain "USD · нет данных"
        }
        rateReads.clear()
        for (invalid in listOf(fixing.replace("19 декабря", "31 февраля"), fixing.replace("19 декабря", "20 декабря"),
            fixing.replace("официальный ", ""), fixing.replace("EUR1", "EUR10"), fixing.replace("\$1", "CNY1"),
            "$fixing\n$fixing", "Прогноз. $fixing")) {
            marketArticle(invalid, fxHeadline)
            report() shouldNotContain "совпадает"
        }
        rateReads.size shouldBe 0
    }

    @Test
    fun `digest reuses the CBR table including failed attempts for an explicit yuan fixing`() {
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        marketArticle("Рубль.\nЦБ РФ снизил официальный курс юаня с 19 декабря на 1,02 копейки, до 12,3702 руб./CNY1.", fxHeadline)
        for (table in listOf(official, null)) {
            fxTable = table
            rateReads.clear()
            val checks = DigestMarketChecks(pages, clock)
            checks.rates(RateSource.CBR)
            val html = macroNews(checks, clock, null, ResearchBudget(2, 0), now)
            html shouldContain if (table == null) "CNY · нет данных" else "CNY · 12,3702 ₽ · совпадает"
            rateReads shouldBe listOf(RateSource.CBR)
        }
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
        macroNews(pages, clock, null, mode = WebMode.INDEX) shouldContain "Расхождение по IMOEX"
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
        reads shouldBe 1
    }

    @Test
    fun `digest calendar shares the decision attempt even on failure and obeys remaining pages`() {
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val empty = ResearchBudget(0, 0)
        val checks = DigestMarketChecks(pages, clock)
        checks.meeting(empty, now) shouldBe null
        reads shouldBe 0
        checks.meeting(ResearchBudget(1, 0), now)!! shouldContain "Сегодня ЦБ опубликовал решение"
        checks.meeting(empty, now.minusSeconds(600)) shouldBe null
        reads shouldBe 1

        val failed = DigestMarketChecks(pages, clock)
        decision = { error("private") }
        marketArticle(lead, headline)
        macroNews(failed, clock, null, ResearchBudget(3, 0), now) shouldContain "Ставку сверить не удалось"
        failed.meeting(ResearchBudget(), now) shouldBe null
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
