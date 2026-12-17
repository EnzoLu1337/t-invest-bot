package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.FetchedPage

class EvidenceCollectorTest {
    private val now = Instant.parse("2026-12-16T12:00:00Z")

    @Test
    fun `extracts compact facts from html and verifies quote locally`() {
        val page = FetchedPage(
            "https://cbr.ru/press/keypr/",
            """
                <html><head><title>Решение по ключевой ставке</title></head>
                <body><h1>Банк России сохранил ключевую ставку</h1>
                <time datetime="2026-12-15">15.12.2026</time>
                <p>С 15.12.2026 ключевая ставка сохранена на уровне 16,00% годовых.</p>
                <p>Решение относится к RU000A10F397 и SBER.</p></body></html>
            """.trimIndent(),
            now,
        )

        val records = EvidenceCollector.collect(listOf(page), now)

        records.map { it.metric to it.value } shouldContainExactly listOf(
            "percentage" to "16",
        )
        records.single().title shouldBe "Банк России сохранил ключевую ставку"
        records.single().eventDate shouldBe LocalDate.of(2026, 12, 15)
        records.single().isin shouldBe "RU000A10F397"
        records.single().ticker shouldBe "SBER"
        records.single().verification shouldBe Verification.CONFIRMED
        records.single().freshness shouldBe ClaimAge.RECENT
    }

    @Test
    fun `extracts publication instant from time metadata`() {
        val page = FetchedPage(
            "https://example.test/release",
            """
                <h1>Публикация SBER</h1>
                <time datetime="2026-12-16T09:30:00Z">16.12.2026</time>
                <p>SBER показал результат 12,5%.</p>
            """.trimIndent(),
            now,
        )

        val record = EvidenceCollector.collect(listOf(page), now).single()

        record.publishedAt shouldBe Instant.parse("2026-12-16T09:30:00Z")
        record.eventDate shouldBe null
    }

    @Test
    fun `extracts publication instant from article metadata when time tag is absent`() {
        val page = FetchedPage(
            "https://example.test/release",
            """
                <meta property="article:published_time" content="2026-12-16T08:15:00Z">
                <h1>Публикация SBER</h1>
                <p>SBER показал результат 12,5%.</p>
            """.trimIndent(),
            now,
        )

        EvidenceCollector.collect(listOf(page), now).single().publishedAt shouldBe
            Instant.parse("2026-12-16T08:15:00Z")

        val reversed = page.copy(text = page.text.replace(
            "property=\"article:published_time\" content=\"2026-12-16T08:15:00Z\"",
            "content=\"2026-12-16T08:15:00Z\" property=\"article:published_time\"",
        ))
        EvidenceCollector.collect(listOf(reversed), now).single().publishedAt shouldBe
            Instant.parse("2026-12-16T08:15:00Z")
    }

    @Test
    fun `extracts publication instant from json ld`() {
        val page = FetchedPage(
            "https://example.test/release",
            """
                <script type="application/ld+json">{"@type":"NewsArticle","datePublished":"2026-12-16T07:45:00Z"}</script>
                <h1>Публикация SBER</h1>
                <p>SBER показал результат 12,5%.</p>
            """.trimIndent(),
            now,
        )

        EvidenceCollector.collect(listOf(page), now).single().publishedAt shouldBe
            Instant.parse("2026-12-16T07:45:00Z")
    }

    @Test
    fun `future publication metadata stays unverified`() {
        val page = FetchedPage(
            "https://cbr.ru/press/keypr/",
            """
                <meta property="article:published_time" content="2026-12-17T07:45:00Z">
                <h1>Банк России</h1>
                <p>Ставка 16%.</p>
            """.trimIndent(),
            now,
        )

        EvidenceCollector.collect(listOf(page), now).single().verification shouldBe Verification.UNVERIFIED
    }

    @Test
    fun `deduplicates same publication and keeps conflicting publishers contested`() {
        val first = FetchedPage("https://cbr.ru/currency_base/daily/", "<h1>Курс на 16.12.2026 USD 83,36 RUB</h1>", now)
        val duplicate = first.copy()
        val conflict = FetchedPage("https://finmarket.ru/currency/rates/", "<h1>Курс на 16.12.2026 USD 83,40 ₽</h1>", now)

        val records = EvidenceCollector.collect(listOf(first, duplicate, conflict), now)

        records.size shouldBe 2
        records.map { it.verification }.toSet() shouldBe setOf(Verification.CONTESTED)
    }

    @Test
    fun `unrelated percentages and undated rates cannot corroborate or contest each other`() {
        val pages = listOf(
            FetchedPage("https://rbc.ru/a", "SBER на 16.12.2026 доходность 12%. USD 80 RUB.", now),
            FetchedPage("https://interfax.ru/b", "GAZP на 16.12.2026 доходность 15%. USD 82 RUB.", now),
            FetchedPage("https://finmarket.ru/c", "SBER на 16.12.2026 прибыль выросла на 12%.", now),
        )
        val records = EvidenceCollector.collect(pages, now)
        records.size shouldBe 5
        records.map { it.verification }.distinct() shouldBe listOf(Verification.REPORTED)
    }

    @Test
    fun `preserves dates and decimals in quotes and rejects incidental or invalid dates`() {
        val text = "Выпуск 12.12.2026. С 31.02.2026 SBER 12,5%. С 16.12.2026 SBER 13.5%."
        val records = EvidenceCollector.collect(listOf(FetchedPage("https://moex.com/a", text, now)), now)
        records.map { it.eventDate } shouldBe listOf(null, LocalDate.parse("2026-12-16"))
        records.map { it.quote } shouldBe listOf("С 31.02.2026 SBER 12,5%.", "С 16.12.2026 SBER 13.5%.")
    }

    @Test
    fun `only structured article metadata can provide a JSON publication date`() {
        val date = """{"datePublished":"2026-12-16T07:45:00Z"}"""
        for (markup in listOf(date, "<script>$date</script>", "<script type='application/ld+json'>broken $date</script>",
            "<script type='application/ld+json'>$date</script>")) {
            val page = FetchedPage("https://moex.com/a", "$markup<p>SBER 10%</p>", now)
            EvidenceCollector.collect(listOf(page), now).single().publishedAt shouldBe null
        }
    }
}
