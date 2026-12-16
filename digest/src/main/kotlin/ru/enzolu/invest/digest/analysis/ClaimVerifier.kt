package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.time.moscowDate

internal enum class Verification { CONFIRMED, REPORTED, UNVERIFIED, CONTESTED }
internal enum class ClaimAge { RECENT, BACKGROUND, UNDATED, UPCOMING }
internal enum class SourceTier { PRIMARY, REPUTABLE, OTHER }

internal data class ClaimInput(
    val url: String, val quote: String, val metricKey: String?, val valueText: String?, val unit: String?,
    val eventDate: LocalDate?, val publishedAt: Instant? = null, val topic: String = "FX",
    val statement: String = quote, val instrumentUid: InstrumentUid? = null,
)

internal data class Claim(
    val id: String, val input: ClaimInput, val publisher: String?, val sourceTier: SourceTier,
    val fetchedAt: Instant?, val value: BigDecimal?, val verification: Verification, val freshness: ClaimAge,
)

internal object ClaimVerifier {
    private val primary = setOf("cbr.ru", "moex.com", "minfin.gov.ru", "rosstat.gov.ru", "e-disclosure.ru",
        "acra-ratings.ru", "raexpert.ru", "nkr-rating.ru", "ra-national.ru")
    private val reputable = setOf("interfax.ru", "rbc.ru", "vedomosti.ru", "kommersant.ru", "finmarket.ru")
    private val spaces = Regex("""(?U)\s+""")
    private val quotes = Regex("[«»“”„]")
    private val dashes = Regex("[–—‑]")
    private val number = Regex("""(?<![\d.,+\-])[+\-]?\d+(?:[.,]\d+)?(?!\d|[.,]\d)""")

    fun normalize(text: String) = text.trim().replace(spaces, " ").replace(quotes, "\"").replace(dashes, "-")

    private fun publisher(url: String): String? {
        val uri = try { URI(url) } catch (_: java.net.URISyntaxException) { return null }
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443)) return null
        val host = uri.host?.lowercase() ?: return null
        return (primary + reputable).find { host == it || host.endsWith(".$it") }
    }

    fun verify(inputs: List<ClaimInput>, pages: List<FetchedPage>, now: Instant): List<Claim> {
        val fetched = pages.groupBy { it.url }
        val claims = inputs.mapIndexed { index, input ->
            val page = fetched[input.url]?.singleOrNull()
            val domain = publisher(input.url)
            val tier = when (domain) {
                in primary -> SourceTier.PRIMARY
                in reputable -> SourceTier.REPUTABLE
                else -> SourceTier.OTHER
            }
            val value = input.valueText?.takeIf { raw -> number.findAll(input.quote).any { it.value == raw } }
                ?.replace(',', '.')?.toBigDecimalOrNull()
            val validValue = if (input.valueText == null) input.unit == null else value != null && !input.unit.isNullOrBlank()
            val valid = page != null && page.fetchedAt <= now && (input.publishedAt == null || input.publishedAt <= page.fetchedAt) &&
                input.quote.isNotBlank() && input.quote.length <= 300 && normalize(input.quote) in normalize(page.text) && validValue
            val status = when {
                !valid || tier == SourceTier.OTHER -> Verification.UNVERIFIED
                tier == SourceTier.PRIMARY -> Verification.CONFIRMED
                else -> Verification.REPORTED
            }
            val date = input.eventDate ?: input.publishedAt?.moscowDate()
            val age = when {
                date == null -> ClaimAge.UNDATED
                date > now.moscowDate() -> ClaimAge.UPCOMING
                date < now.moscowDate().minusDays(2) -> ClaimAge.BACKGROUND
                else -> ClaimAge.RECENT
            }
            Claim("C${index + 1}", input, domain, tier, page?.fetchedAt, value, status, age)
        }
        fun key(claim: Claim) = with(claim.input) {
            if (claim.value == null) Triple(metricKey, eventDate, normalize(statement))
            else Triple(metricKey, null, unit)
        }
        val groups = claims.filter { it.verification != Verification.UNVERIFIED &&
            !it.input.metricKey.isNullOrBlank() }.groupBy(::key)
        return claims.map { claim ->
            val group = groups[key(claim)].orEmpty()
            when {
                claim !in group -> claim
                group.distinctBy { it.value?.stripTrailingZeros() }.size > 1 -> claim.copy(verification = Verification.CONTESTED)
                group.distinctBy { it.publisher }.size > 1 -> claim.copy(verification = Verification.CONFIRMED)
                else -> claim
            }
        }
    }
}
