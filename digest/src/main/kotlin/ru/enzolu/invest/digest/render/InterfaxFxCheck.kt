package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.InterfaxArticle
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.moscowDate

private val currencyTitle = Regex(
    """(?iuU)\b(?:рубл[ьяюе]|официальн\p{L}* курс\p{L}*)\b.*\b(?:юан\p{L}*|доллар\p{L}*|евро)\b"""
)

internal fun Headline.interfaxTheme(now: Instant): String? {
    if (publishedAt > now || publishedAt.moscowDate() < now.moscowDate().minusDays(2)) return null
    return if (currencyTitle.containsMatchIn(title)) WebMode.FX.theme else marketTheme(now)
}

private val fixingDate = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))
private const val ACTION = "(?:поднял|повысил|увеличил|снизил|понизил|установил)"
private const val CURRENCY = "(доллара|евро|юаня)"
private const val TARGET = """(?: на [0-9]{1,3}(?:,[0-9]{1,2})? копе(?:йку|йки|ек),)? до ([0-9]{1,5},[0-9]{4}) руб\./(\$1|EUR1|CNY1)"""
private val fixing = Regex(
    """(?:ЦБ РФ|Банк России) $ACTION официальный курс $CURRENCY с ([0-9]{1,2} [а-я]+)$TARGET""" +
        """(?:,? (?:и|а) $ACTION курс $CURRENCY$TARGET)?\."""
)

private fun code(name: String, unit: String): String? = when (name to unit) {
    "доллара" to "$1" -> "USD"
    "евро" to "EUR1" -> "EUR"
    "юаня" to "CNY1" -> "CNY"
    else -> null
}

/** Interfax quotes the fixing after the change in kopecks. Only the rubles-per-unit targets are comparable. */
internal fun fxCheck(
    article: InterfaxArticle, pages: ResearchPages, query: ResearchBudget.Query, clock: Clock,
): String? {
    val match = article.page.text.lineSequence().take(2).mapNotNull(fixing::matchEntire).singleOrNull() ?: return null
    val (name, date, raw, unit, otherName, otherRaw, otherUnit) = match.destructured
    val published = article.headline.publishedAt.moscowDate()
    val effective = listOf(published, published.plusDays(1)).singleOrNull { fixingDate.format(it) == date } ?: return null
    val reported = linkedMapOf((code(name, unit) ?: return null) to raw)
    if (otherName.isNotEmpty()) {
        val currency = code(otherName, otherUnit) ?: return null
        if (reported.put(currency, otherRaw) != null) return null
    }
    if (reported.values.any { it.replace(',', '.').toBigDecimal().signum() <= 0 }) return null

    val source = RateSource.CBR
    val table = runCatching {
        if (pages is DigestMarketChecks && pages.attempted(source)) pages.rates(source)
        else query.page { pages.rates(source) }
    }.getOrNull()?.takeIf { it.page.url == source.url && it.date == effective }
    val official = verifiedRateRows(listOfNotNull(table), clock)
        .filter { it.verification == Verification.CONFIRMED }.associateBy { it.input.topic }
    return buildString {
        append("""<a href="${source.url}">Курсы ЦБ с ${RuFormat.date(effective)}</a>""")
        if (effective > clock.instant().moscowDate()) append(" · ещё не действуют")
        for ((currency, value) in reported) {
            val actual = official[currency]?.value
            append("\n$currency · ")
            when {
                actual == null -> append("нет данных ЦБ за эту дату · Интерфакс $value ₽")
                actual.compareTo(value.replace(',', '.').toBigDecimal()) == 0 -> append("$value ₽ · совпадает")
                else -> append("расхождение · Интерфакс $value ₽ · ЦБ ${RuFormat.number(actual, 4)} ₽")
            }
        }
    }
}
