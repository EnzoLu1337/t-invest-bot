package ru.enzolu.invest.digest.analysis

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.time.moscowDate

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
    val value: String,
    val unit: String,
    val quote: String,
    val verification: Verification,
    val freshness: ClaimAge,
)

internal object EvidenceCollector {
    private val tag = Regex("<[^>]*>")
    private val whitespace = Regex("\\s+")
    private val title = Regex("(?is)<(?:h1|title)[^>]*>(.*?)</(?:h1|title)>")
    private val publishedTime = Regex("(?is)<time\\b[^>]*\\bdatetime\\s*=\\s*[\\\"']([^\\\"']+)[\\\"'][^>]*>")
    private val publishedMeta = Regex(
        "(?is)<meta\\b[^>]*(?:property|name)\\s*=\\s*[\\\"'](?:article:published_time|datePublished)[\\\"'][^>]*\\bcontent\\s*=\\s*[\\\"']([^\\\"']+)[\\\"'][^>]*>",
    )
    private val publishedMetaReversed = Regex(
        "(?is)<meta\\b[^>]*\\bcontent\\s*=\\s*[\\\"']([^\\\"']+)[\\\"'][^>]*(?:property|name)\\s*=\\s*[\\\"'](?:article:published_time|datePublished)[\\\"'][^>]*>",
    )
    private val publishedJsonLd = Regex(
        "(?is)\\\"datePublished\\\"\\s*:\\s*\\\"([^\\\"]+)\\\"",
    )
    private val isoDate = Regex("\\b(20\\d{2}-\\d{2}-\\d{2})\\b")
    private val ruDate = Regex("\\b(\\d{1,2}\\.\\d{1,2}\\.20\\d{2})\\b")
    private val isinPattern = Regex("\\b[A-Z]{2}[A-Z0-9]{9}[0-9]\\b")
    private val tickerPattern = Regex("\\b[A-Z][A-Z0-9]{1,5}\\b")
    private val percent = Regex("(?<![\\d.,])([+\\-]?\\d+(?:[.,]\\d+)?)\\s*%")
    private val currency = Regex("\\b(USD|EUR|CNY)\\b\\s*([+\\-]?\\d+(?:[.,]\\d+)?)\\s*(?:₽|руб\\.?|RUB)\\b", RegexOption.IGNORE_CASE)

    fun collect(pages: List<FetchedPage>, now: Instant): List<EvidenceRecord> {
        val documents = pages.map { page ->
            val plain = plainText(page.text)
            page to ParsedDocument(
                plain = plain,
                title = (Regex("(?is)<h1[^>]*>(.*?)</h1>").find(page.text)
                    ?: title.find(page.text))?.groupValues?.get(1)?.let(::plainText)?.takeIf(String::isNotBlank)
                    ?: plain.take(120),
                eventDate = extractDate(plain),
                publishedAt = publicationInstant(page.text),
            )
        }.distinctBy { (page, document) -> page.url to document.plain }

        val inputs = documents.flatMap { (page, document) -> facts(page, document) }
        if (inputs.isEmpty()) return emptyList()
        val verified = ClaimVerifier.verify(inputs.map { it.input }, documents.map { (page, doc) ->
            page.copy(text = doc.plain)
        }, now)
        return inputs.zip(verified).map { (fact, claim) ->
            EvidenceRecord(
                source = claim.input.url,
                publisher = claim.publisher,
                title = fact.document.title,
                publishedAt = claim.input.publishedAt,
                eventDate = claim.input.eventDate,
                ticker = fact.document.ticker,
                isin = fact.document.isin,
                metric = fact.metric,
                value = claim.value?.stripTrailingZeros()?.toPlainString() ?: fact.value,
                unit = fact.unit,
                quote = claim.input.quote,
                verification = claim.verification,
                freshness = claim.freshness,
            )
        }
    }

    private fun facts(page: FetchedPage, document: ParsedDocument): List<Fact> {
        val subject = document.ticker ?: document.isin
        return buildList {
            percent.find(document.plain)?.let { match ->
                add(Fact(document, "percentage", canonical(match.groupValues[1]), match.groupValues[1], "%", match.range, subject))
            }
            currency.findAll(document.plain).forEach { match ->
                add(Fact(document, "currency:${match.groupValues[1].uppercase(Locale.ROOT)}", canonical(match.groupValues[2]), match.groupValues[2], "RUB", match.range, subject))
            }
        }.map { fact ->
            val quote = document.plain.substring(sentenceStart(document.plain, fact.range.first), sentenceEnd(document.plain, fact.range.last + 1))
            fact.copy(input = ClaimInput(
                url = page.url,
                quote = quote,
                metricKey = "${fact.metric}:${document.eventDate ?: "undated"}:${fact.unit}",
                valueText = fact.rawValue,
                unit = fact.unit,
                eventDate = document.eventDate,
                publishedAt = document.publishedAt,
                topic = fact.metric,
                statement = quote,
            ))
        }
    }

    private fun plainText(html: String): String = html.replace(Regex("(?is)<script.*?</script>|<style.*?</style>"), "")
        .replace(tag, " ").replace("&nbsp;", " ").replace("&amp;", "&").replace(whitespace, " ").trim()

    private fun extractDate(text: String): LocalDate? = isoDate.find(text)?.groupValues?.get(1)?.let {
        runCatching { LocalDate.parse(it) }.getOrNull()
    } ?: ruDate.find(text)?.groupValues?.get(1)?.let {
        try { LocalDate.parse(it, DateTimeFormatter.ofPattern("d.M.uuuu", Locale.ROOT)) } catch (_: DateTimeParseException) { null }
    }

    private fun publicationInstant(html: String): Instant? = listOfNotNull(
        publishedTime.find(html)?.groupValues?.get(1),
        publishedMeta.find(html)?.groupValues?.get(1),
        publishedMetaReversed.find(html)?.groupValues?.get(1),
        publishedJsonLd.find(html)?.groupValues?.get(1),
    ).firstNotNullOfOrNull { value -> runCatching { Instant.parse(value) }.getOrNull() }

    private fun canonical(raw: String) = raw.replace(',', '.').toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString() ?: raw
    private fun sentenceStart(text: String, index: Int) = (text.substring(0, index).lastIndexOfAny(charArrayOf('.', '!', '?')).let { if (it < 0) 0 else it + 1 }).coerceAtLeast(0)
    private fun sentenceEnd(text: String, index: Int) = text.indexOfAny(charArrayOf('.', '!', '?'), index).let { if (it < 0) text.length else it + 1 }

    private data class ParsedDocument(
        val plain: String, val title: String, val eventDate: LocalDate?, val publishedAt: Instant?,
    ) {
        val isin: String? get() = isinPattern.find(plain)?.value
        val ticker: String? get() = tickerPattern.findAll(plain).map { it.value }.firstOrNull { it !in setOf("USD", "EUR", "CNY", "RUB", "HTML") }
    }

    private data class Fact(
        val document: ParsedDocument,
        val metric: String,
        val value: String,
        val rawValue: String,
        val unit: String,
        val range: IntRange,
        val subject: String?,
        val input: ClaimInput = ClaimInput("", "", null, null, null, null),
    )
}
