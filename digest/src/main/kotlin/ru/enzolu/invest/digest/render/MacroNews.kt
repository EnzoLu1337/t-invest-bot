package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.ClaimAge
import ru.enzolu.invest.digest.analysis.ClaimInput
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.domain.port.INTERFAX_BUSINESS
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.MOSCOW

private val publishedTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)

internal fun macroNews(pages: ResearchPages, clock: Clock, search: (() -> List<Int>?)?): String {
    val query = checkNotNull(ResearchBudget(maxPages = 3, maxExtractions = 0).query())
    val found = search?.let { runCatching { query.search(it) }.getOrNull() }
    val index = runCatching { query.page(pages::interfaxIndex) }.getOrNull()
    val now = clock.instant()
    val listing = index.orEmpty().distinct().groupBy { it.id }
    val recent = listing.values.mapNotNull { it.singleOrNull() }
        .filter { it.marketTheme(now) != null }.sortedByDescending { it.publishedAt }.map { it.id }
    // Reserve room for a recent listing even if discovery returns old or irrelevant pages.
    val extra = found.orEmpty().distinct().filter { it > 0 && it !in listing }
    val ids = (extra.take(1) + recent + extra.drop(1)).take(2)
    val entries = ids.mapNotNull { id ->
        val article = runCatching { query.page { pages.interfaxArticle(id) } }.getOrNull() ?: return@mapNotNull null
        val (item, page) = article
        if (item.id != id || page.url != INTERFAX_BUSINESS + id || listing[id].orEmpty().any { it != item })
            return@mapNotNull null
        val theme = item.marketTheme(clock.instant()) ?: return@mapNotNull null
        val quote = Publication.candidate(page.text, page.fetchedAt)?.quote ?: return@mapNotNull null
        val input = ClaimInput(page.url, quote, null, null, null, null, item.publishedAt, topic = "MACRO_SCAN")
        val claim = ClaimVerifier.verify(listOf(input), listOf(page), clock.instant()).single()
        if (claim.verification != Verification.REPORTED || claim.freshness != ClaimAge.RECENT) return@mapNotNull null
        val suffix = if (quote == page.text) "" else "…"
        "$theme · ${publishedTime.format(item.publishedAt)} МСК\n" +
            """<a href="${page.url}">${escapeHtml(item.title)}</a>""" + "\n${escapeHtml(quote)}$suffix"
    }
    return buildString {
        append("<b>Новости рынка · Интерфакс</b>\nЗа три дня · один источник · время публикации")
        if (search != null) append(when {
            found == null -> "\nПоиск недоступен. Использована только лента."
            found.isEmpty() -> "\nПоиск не нашёл подходящих ссылок."
            else -> "\nПоиск и лента Интерфакса."
        })
        if (index == null) append("\nЛента недоступна.")
        if (entries.size < ids.size) append("\nЧасть статей не прошла проверку или недоступна.")
        if (entries.isEmpty()) append("\nНет подходящих публикаций для показа.")
        else append(entries.joinToString("\n\n", prefix = "\n\n"))
    }
}
