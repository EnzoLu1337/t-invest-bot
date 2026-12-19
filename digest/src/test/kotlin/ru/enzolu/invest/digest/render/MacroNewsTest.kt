package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.InterfaxArticle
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
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = error("rates")
        override fun mirror(item: Headline) = error("mirror")
        override fun interfaxIndex() = index
        override fun interfaxArticle(id: Int) = load(id).also { calls += id }
    }
    private fun report(search: (() -> List<Int>?)? = null) =
        macroNews(pages, Clock.fixed(now, ZoneOffset.UTC), search)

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
