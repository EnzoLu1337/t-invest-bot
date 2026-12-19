package ru.enzolu.invest.digest.render

import java.time.LocalDate
import ru.enzolu.invest.digest.analysis.DividendChange
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.MarketChange
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.ScheduledReport
import ru.enzolu.invest.domain.port.Headline

/** Plan before either button runs. Only the first two events can request both sources.
 * The two feeds and up to two digest market tables still fit the ten-query budget:
 * one feed query + five initial checks + two follow-ups + two tables.
 */
internal class EventQueryPlan(
    scan: EventScan,
    val matches: Map<ResearchEvent, Headline?>,
    cbr: CbrReview?,
    today: LocalDate,
    directSources: Boolean,
) {
    val shown = scan.priorities { matches[it] != null || cbr?.matches?.get(it) != null }.take(EVENT_LIMIT)
    private val market = shown.filter { it.evidence is MarketChange }.take(MARKET_LIMIT)
    val direct = if (directSources) shown.filter { it.hasDirectSource(today) }.toSet() else emptySet()
    val selected = shown.filterIndexed { rank, event -> rank < DEEP_LIMIT || event !in direct }
        .mapNotNull { matches[it] }.distinctBy { it.id }.take(ARTICLE_LIMIT)

    private fun ResearchEvent.hasDirectSource(today: LocalDate) = when (val change = evidence) {
        is MarketChange -> this in market
        is DividendChange -> !change.cancelled && change.issuer != null && change.perShare != null
        is ScheduledReport -> date <= today && change.issuer != null && change.endMonth != null && change.year in 1900..2100
        else -> false
    }

    companion object {
        private const val EVENT_LIMIT = 5
        private const val DEEP_LIMIT = 2
        const val ARTICLE_LIMIT = 2
        private const val MARKET_LIMIT = 2
    }
}
