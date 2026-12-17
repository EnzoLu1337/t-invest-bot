package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.ArticleSource
import ru.enzolu.invest.domain.port.CandidateExcerpt
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline

internal enum class ArticleMetric { MAIN_LIMIT, MARKET_RISK_UPPER, MARKET_RISK_LOWER, REPO_UPPER, REPO_LOWER }

internal data class ArticleFinding(
    val uid: InstrumentUid, val metric: ArticleMetric, val date: LocalDate, val minute: LocalTime?,
    val percent: BigDecimal?, val verification: Verification,
)

/** Only public feed data participates in remote request selection. */
internal object CandidateArticles {
    private val ticker = Regex("[A-Z][A-Z0-9]{2,5}")

    fun select(recent: List<Headline>): List<Headline> = recent.groupBy { it.id }.values.mapNotNull { rows ->
        val item = rows.singleOrNull() ?: return@mapNotNull null
        val tokens = securityToken.findAll(item.title).map { it.value }.toList()
        val rank = when {
            tokens.any(::validIsin) || tokens.any { ticker.matches(it) && "ценной бумаги $it" in item.title } -> 0
            tokens.any(ticker::matches) -> 1
            else -> return@mapNotNull null
        }
        item to rank
    }.sortedBy { it.second }.take(2).map { it.first }

    private val timestamp = DateTimeFormatter.ofPattern("dd.MM.uuuu, HH-mm").withResolverStyle(ResolverStyle.STRICT)
    private const val NUMBER = """-?\d{1,9}(?:[.,]\d{1,6})?"""
    private const val PREFIX = """^(\d{2}\.\d{2}\.\d{4}, \d{2}-\d{2}) \(мск\) изменены значения (верхней|нижней) границы ценового коридора """
    private const val SUFFIX = """ %\) ценной бумаги ([A-Z0-9]{3,12}) \([^()]{1,60}\)\.?$"""
    private val market = Regex(PREFIX + """\(до $NUMBER\) и диапазона оценки рыночных рисков \(до $NUMBER руб\., эквивалентно ставке ($NUMBER)""" + SUFFIX)
    private val repo = Regex(PREFIX + """РЕПО с кодом расчетов Y0/Y1Dt \(до ($NUMBER) %\), ставки переноса и диапазона оценки процентных рисков \(до $NUMBER руб\., эквивалентно ставке $NUMBER""" + SUFFIX)
    private val signed = Regex("""\+\d+(?:,\d+)?(?= ?%)""")

    private data class Measure(val metric: ArticleMetric, val code: String, val date: LocalDate,
        val minute: LocalTime?, val raw: String)

    private fun measure(text: String): Measure? {
        val event = PublicationEvents.from(text)
        if (event?.limitPercent != null && event.code != null) {
            val raw = signed.find(text)?.value ?: return null
            return Measure(ArticleMetric.MAIN_LIMIT, event.code, event.starts, null, raw)
        }
        val boundary = repo.matchEntire(text)
        val match = boundary ?: market.matchEntire(text) ?: return null
        val (stamp, side, value, code) = match.destructured
        val time = try {
            LocalDateTime.parse(stamp, timestamp)
        } catch (_: DateTimeParseException) {
            return null
        }
        val metric = when {
            boundary == null && side == "верхней" -> ArticleMetric.MARKET_RISK_UPPER
            boundary == null -> ArticleMetric.MARKET_RISK_LOWER
            side == "верхней" -> ArticleMetric.REPO_UPPER
            else -> ArticleMetric.REPO_LOWER
        }
        return Measure(metric, code, time.toLocalDate(), time.toLocalTime(), value)
    }

    private data class Reading(val id: Int, val measure: Measure, val page: FetchedPage, val input: ClaimInput)

    fun verify(items: List<Headline>, excerpts: List<CandidateExcerpt>, codes: Map<String, InstrumentUid?>,
        at: Instant): Map<Int, ArticleFinding> {
        val readings = excerpts.mapNotNull { excerpt ->
            val item = items.singleOrNull { it.id == excerpt.id } ?: return@mapNotNull null
            val publication = excerpt.publication
            val fact = measure(publication.quote) ?: return@mapNotNull null
            val uid = codes[fact.code] ?: return@mapNotNull null
            if (securityToken.findAll(item.title).none { it.value == fact.code }) return@mapNotNull null
            val url = when (excerpt.source) {
                ArticleSource.ISS -> "https://iss.moex.com/iss/sitenews/${item.id}.json"
                ArticleSource.WEBSITE -> "https://www.moex.com/n${item.id}"
            }
            val key = "MOEX:${fact.metric}:${fact.code}:${fact.date}:${fact.minute}"
            val input = ClaimInput(url, publication.quote, key, fact.raw, "%", fact.date, item.publishedAt,
                topic = fact.metric.name, instrumentUid = uid)
            Reading(item.id, fact, FetchedPage(url, publication.quote, publication.fetchedAt), input)
        }
        val claims = ClaimVerifier.verify(readings.map { it.input }, readings.map { it.page }, at)
        return readings.zip(claims).filter { it.second.verification != Verification.UNVERIFIED }
            .groupBy { it.first.id }.mapNotNull { (id, rows) ->
                val (reading, claim) = rows.first()
                val disputed = rows.any { it.second.verification == Verification.CONTESTED }
                val paired = rows.map { it.first.page.url }.distinct().size == 2 && rows.all { it.second.input.metricKey == claim.input.metricKey }
                if (!paired && !disputed) return@mapNotNull null
                val fact = reading.measure
                id to ArticleFinding(requireNotNull(claim.input.instrumentUid), fact.metric, fact.date, fact.minute,
                    claim.value.takeUnless { disputed }, if (disputed) Verification.CONTESTED else Verification.CONFIRMED)
            }.toMap()
    }
}
