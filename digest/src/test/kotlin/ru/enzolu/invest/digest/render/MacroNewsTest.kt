package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.InterfaxArticle
import ru.enzolu.invest.domain.port.KEY_DECISION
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
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = error("rates")
        override fun mirror(item: Headline) = error("mirror")
        override fun interfaxIndex() = index
        override fun keyDecision(): FetchedPage? {
            reads++
            return decision()
        }
        override fun interfaxArticle(id: Int) = load(id).also { calls += id }
    }
    private fun report(search: (() -> List<Int>?)? = null) =
        macroNews(pages, Clock.fixed(now, ZoneOffset.UTC), search)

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
