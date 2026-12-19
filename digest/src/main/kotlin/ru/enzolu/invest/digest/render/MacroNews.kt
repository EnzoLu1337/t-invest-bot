package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.ClaimAge
import ru.enzolu.invest.digest.analysis.ClaimInput
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.domain.port.INTERFAX_BUSINESS
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

private val publishedTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)

private val reportedDecision = Regex(
    """(?:после (?:ожидаемого )?решения Банка России|Совет директоров Банка России принял решение) """ +
        """(сохранить|повысить|снизить) ключевую ставку (?:на [0-9]+ б\. ?п\. )?(на уровне|до) """ +
        """([1-9][0-9]?(?:,[0-9]{1,2})?)% годовых(?=[., ]|$)"""
)

private fun rateCheck(
    quote: String, published: Instant, report: KeyRateReport, query: ResearchBudget.Query,
): String? {
    val (action, preposition, rate) = reportedDecision.findAll(quote).singleOrNull()?.destructured ?: return null
    if ((action == "сохранить") != (preposition == "на уровне")) return null
    val official = report.readDecision(query)?.takeIf { it.day == published.moscowDate() }
        ?: return "Ставку сверить не удалось."
    val same = action == official.action && rate.replace(',', '.').toBigDecimal()
        .compareTo(official.rate.replace(',', '.').toBigDecimal()) == 0
    val status = if (same) "Ставка и действие совпадают" else "<b>Расхождение</b> · Интерфакс · $action · $rate%"
    return """$status · <a href="$KEY_DECISION">ЦБ от ${RuFormat.date(official.day)}</a> · ${official.action} · ${official.rate}%"""
}

enum class WebMode(val theme: String?) { GENERAL(null), INDEX("Рынок"), FX("Валюты") }

internal fun macroNews(
    pages: ResearchPages, clock: Clock, search: (() -> List<Int>?)?,
    budget: ResearchBudget = ResearchBudget(maxPages = 3, maxExtractions = 0),
    capturedAt: Instant? = null, mode: WebMode = WebMode.GENERAL,
): String {
    val query = budget.query() ?: return "Интерфакс · лимит проверок исчерпан."
    require(mode == WebMode.GENERAL || search == null)
    val found = search?.let { runCatching { query.search(it) }.getOrNull() }
    val index = runCatching { query.page(pages::interfaxIndex) }.getOrNull()
    val now = capturedAt ?: clock.instant()
    val listing = index.orEmpty().distinct().groupBy { it.id }
    val recent = listing.values.mapNotNull { it.singleOrNull() }
        .filter { item ->
            val theme = item.interfaxTheme(now)
            theme != null && (mode.theme == null || theme == mode.theme)
        }
        .sortedByDescending { it.publishedAt }.map { it.id }
    // Reserve room for a recent listing even if discovery returns old or irrelevant pages.
    val extra = found.orEmpty().distinct().filter { it > 0 && it !in listing }
    val ids = (extra.take(1) + recent + extra.drop(1)).take(if (capturedAt == null && mode == WebMode.GENERAL) 2 else 1)
    var comparison: String? = null
    val entries = mutableListOf<String>()
    for (id in ids) {
        val article = runCatching { query.page { pages.interfaxArticle(id) } }.getOrNull() ?: continue
        val (item, page) = article
        if (item.id != id || page.url != INTERFAX_BUSINESS + id || listing[id].orEmpty().any { it != item })
            continue
        val theme = item.interfaxTheme(now) ?: continue
        val lead = page.text.substringBefore('\n')
        val quote = Publication.candidate(lead, page.fetchedAt)?.quote ?: continue
        val input = ClaimInput(page.url, quote, null, null, null, null, item.publishedAt, topic = "MACRO_SCAN")
        val claim = ClaimVerifier.verify(listOf(input), listOf(page), clock.instant()).single()
        if (claim.verification != Verification.REPORTED || claim.freshness != ClaimAge.RECENT) continue
        // A primary comparison takes the last page slot in place of a second article.
        if (id == ids.first() && theme == WebMode.FX.theme) {
            comparison = fxCheck(article, pages, query, clock)
        } else if (id == ids.first()) {
            val rate = if (mode == WebMode.INDEX) null else rateCheck(quote, item.publishedAt, KeyRateReport(pages, clock), query)
            val close = indexCheck(page.text, item.publishedAt, pages, query, cachedOnly = rate != null)
            comparison = listOfNotNull(rate, close).joinToString("\n").ifEmpty { null }
        }
        val link = """<a href="${page.url}">${escapeHtml(item.title)}</a>"""
        val time = publishedTime.format(item.publishedAt)
        entries += if (capturedAt != null) {
            "Интерфакс · $time МСК · $link"
        } else {
            val suffix = if (quote == lead) "" else "…"
            "$theme · $time МСК\n$link\n${escapeHtml(quote)}$suffix"
        }
        if (comparison != null) break
    }
    if (capturedAt != null) return when {
        index == null -> "Лента Интерфакса недоступна."
        ids.isEmpty() -> ""
        entries.isEmpty() -> "Интерфакс · статью проверить не удалось."
        else -> listOfNotNull(entries.single(), comparison).joinToString("\n")
    }
    return buildString {
        append("<b>Новости рынка · Интерфакс</b>\nЗа три дня · время публикации")
        if (comparison == null) append(" · один источник")
        if (mode == WebMode.FX) {
            append("\nПроверка курсов ЦБ")
            if (comparison == null) append("\nНет подходящих данных об официальных курсах.")
        } else if (mode == WebMode.INDEX) {
            append("\nПроверка IMOEX · основная сессия")
            if (comparison == null) append("\nНет подходящих данных о закрытии.")
        }
        if (search != null) append(when {
            found == null -> "\nПоиск недоступен. Использована только лента."
            found.isEmpty() -> "\nПоиск не нашёл подходящих ссылок."
            else -> "\nПоиск и лента Интерфакса."
        })
        if (index == null) append("\nЛента недоступна.")
        if (comparison == null && entries.size < ids.size) append("\nЧасть статей не прошла проверку или недоступна.")
        if (entries.isEmpty()) append("\nНет подходящих публикаций для показа.")
        else append(entries.joinToString("\n\n", prefix = "\n\n"))
        comparison?.let { append("\n$it") }
    }
}
