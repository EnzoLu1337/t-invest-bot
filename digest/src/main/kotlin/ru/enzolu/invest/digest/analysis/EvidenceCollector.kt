package ru.enzolu.invest.digest.analysis

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import ru.enzolu.invest.domain.port.FetchedPage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jsoup.Jsoup

/** Compact, deterministic facts extracted from an already fetched public page. */
internal data class EvidenceRecord(
    val source: String,
    val publisher: String?,
    val title: String,
    val publishedAt: Instant?,
    val eventDate: LocalDate?,
    val ticker: String?,
    val isin: String?,
    val metric: String,
    val metricKey: String?,
    val value: String,
    val unit: String,
    val quote: String,
    val verification: Verification,
    val freshness: ClaimAge,
)

internal object EvidenceCollector {
    private val effective = Regex("""(?iuU)\b(?:с|на|с торгового дня) (\d{1,2}\.\d{1,2}\.20\d{2}|20\d{2}-\d{2}-\d{2})\b""")
    private val numeric = DateTimeFormatter.ofPattern("d.M.uuuu", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)
    private val isin = Regex("""\b[A-Z]{2}[A-Z0-9]{9}[0-9]\b""")
    private val ticker = Regex("""\b[A-Z][A-Z0-9]{1,5}\b""")
    private val percent = Regex("""(?<![\d.,+\-])([+\-]?\d+(?:[.,]\d+)?)\s*%""")
    private val currency = Regex("""\b(USD|EUR|CNY)\b\s*(\d+(?:[.,]\d+)?)\s*(?:₽|руб\b\.?|RUB\b)""", RegexOption.IGNORE_CASE)
    private val sentences = Regex("""(?<=[.!?])\s+""")

    private data class Document(val page: FetchedPage, val title: String, val publishedAt: Instant?)
    private data class Fact(val document: Document, val metric: String, val input: ClaimInput, val code: String?, val isin: String?)

    fun collect(pages: List<FetchedPage>, now: Instant): List<EvidenceRecord> = verify(pages.map(::parse), now)

    /** The MOEX adapters already removed markup. Never parse decoded article text as HTML again. */
    fun excerpts(pages: List<FetchedPage>, now: Instant): List<EvidenceRecord> =
        verify(pages.map { Document(it, it.text.take(120), null) }, now)

    private fun verify(documents: List<Document>, now: Instant): List<EvidenceRecord> {
        val unique = documents.distinct()
        val facts = unique.flatMap(::facts)
        val claims = ClaimVerifier.verify(facts.map { it.input }, unique.map { it.page }, now)
        return facts.zip(claims).map { (fact, claim) ->
            EvidenceRecord(
                source = claim.input.url,
                publisher = claim.publisher,
                title = fact.document.title,
                publishedAt = claim.input.publishedAt,
                eventDate = claim.input.eventDate,
                ticker = fact.code,
                isin = fact.isin,
                metric = fact.metric,
                metricKey = claim.input.metricKey,
                value = claim.value?.stripTrailingZeros()?.toPlainString() ?: requireNotNull(claim.input.valueText),
                unit = requireNotNull(claim.input.unit),
                quote = claim.input.quote,
                verification = claim.verification,
                freshness = claim.freshness,
            )
        }
    }

    private fun facts(document: Document): List<Fact> = buildList {
        val plain = document.page.text
        val code = ticker.findAll(plain).map { it.value }.filterNot { it in setOf("USD", "EUR", "CNY", "RUB", "HTML") }
            .distinct().singleOrNull()
        val identifier = isin.findAll(plain).map { it.value }.distinct().singleOrNull()
        for (quote in sentences.splitToSequence(plain)) {
            if (quote.length !in 1..300) continue
            val date = effective.findAll(quote).singleOrNull()?.groupValues?.get(1)?.let {
                runCatching { LocalDate.parse(it, if ('-' in it) DateTimeFormatter.ISO_LOCAL_DATE else numeric) }.getOrNull()
            }
            val restriction = PublicationEvents.from(quote)?.takeIf { it.limitPercent != null }
            fun fact(metric: String, key: String?, raw: String, unit: String) {
                val input = ClaimInput(document.page.url, quote, key, raw, unit, restriction?.starts ?: date,
                    document.publishedAt, topic = metric)
                add(Fact(document, metric, input, restriction?.code ?: code, identifier))
            }
            for (match in percent.findAll(quote)) {
                // A percent sign alone identifies neither a security nor a financial metric.
                val key = restriction?.let { "MOEX:main-session-limit:${it.code}:${it.starts}" }
                fact("percentage", key, match.groupValues[1], "%")
            }
            for (match in currency.findAll(quote)) {
                val metric = "currency:${match.groupValues[1].uppercase(Locale.ROOT)}"
                fact(metric, date?.let { "$metric:$it" }, match.groupValues[2], "RUB")
            }
        }
    }

    private fun parse(page: FetchedPage): Document {
        val doc = Jsoup.parse(page.text)
        val plain = doc.body().text()
        val title = doc.selectFirst("h1")?.text()?.takeIf(String::isNotBlank)
            ?: doc.title().ifBlank { plain.take(120) }
        val dates = buildList {
            doc.select("meta[property=article:published_time], meta[name=datePublished]").forEach { add(it.attr("content")) }
            doc.select("script[type=application/ld+json]").forEach { script ->
                val data = runCatching { Json.parseToJsonElement(script.data()) }.getOrNull() as? JsonObject ?: return@forEach
                if ((data["@type"] as? JsonPrimitive)?.content in setOf("NewsArticle", "Article"))
                    (data["datePublished"] as? JsonPrimitive)?.let { add(it.content) }
            }
            if (isEmpty()) doc.select("time[datetime]").singleOrNull()?.let { add(it.attr("datetime")) }
        }
        val published = dates.mapNotNull { runCatching { Instant.parse(it) }.getOrNull() }.distinct().singleOrNull()
        return Document(page.copy(text = plain), title, published)
    }
}
