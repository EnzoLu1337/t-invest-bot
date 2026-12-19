package ru.enzolu.invest.digest.render

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.time.moscowDate

/** Direct macro reads one listing. Reports reuse their original feed, including failed reads. */
internal class OfzAnnouncements(
    private val source: NewsSource,
    private val reserved: List<Headline> = emptyList(),
    private val feed: (ResearchBudget.Query) -> NewsPage? = { it.page(source::headlines) },
) {
    fun check(target: LocalDate, at: Instant, budget: ResearchBudget): String? {
        val window = target.minusDays(1)..target
        if (at.moscowDate() !in window || reserved.size >= EventQueryPlan.ARTICLE_LIMIT) return null
        val query = budget.query() ?: return null
        val page = try { feed(query) } catch (_: Exception) { null } ?: return null
        if (page.partial) return null
        val item = page.items.singleOrNull {
            it.publishedAt <= at && it.publishedAt.moscowDate() in window &&
                "аукцион" in it.title && "ОФЗ" in it.title
        } ?: return null
        if (item.id <= 0 || reserved.any { it.id == item.id }) return null
        val (day, form, first, second) = title.matchEntire(item.title)?.destructured ?: return null
        if (parseCalendarDate(day) != target || first == second) return null
        if (form == "аукционов" && second.isEmpty()) return null
        val issues = if (second.isEmpty()) setOf(first) else linkedSetOf(first, second)
        val confirmed = try {
            query.page { source.ofzAuction(item, target, issues) }
        } catch (_: Exception) { null }
        if (confirmed == null) return null
        val status = if (second.isEmpty()) "объявлен один выпуск · $first" else "объявлены · $first и $second"
        val line = """$status · <a href="https://www.moex.com/n${item.id}">Мосбиржа</a>"""
        if (confirmed.bids.keys != issues) return line
        return confirmed.bids.entries.sortedBy { it.value.start }
            .joinToString(" · ", prefix = "$line\nСбор заявок на бирже · ") { (id, bid) ->
                "$id ${bid.start}–${bid.end}"
            }
    }

    private companion object {
        val title = Regex(
            """О проведении (\d{1,2} [а-я]+ \d{4}) года (аукциона|аукционов) по размещению ОФЗ """ +
                """выпуска № ?(\d{5})RMFS(?: и выпуска № ?(\d{5})RMFS)?"""
        )
    }
}
