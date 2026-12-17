package ru.enzolu.invest.digest.render

import java.time.Instant
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.time.moscowDate

private const val ARTICLE_LIMIT = 2
private const val EVENT_LIMIT = 5

private val terms = mapOf(
    Topic.DIVIDEND to Regex("""(?iuU)\bдивиденд\p{L}*"""),
    Topic.REPORT to Regex("""(?iuU)\b(?:отч[её]т\p{L}*|МСФО|РСБУ|финансов\p{L}* результат\p{L}*)\b"""),
    Topic.OFFER to Regex("""(?iuU)\b(?:оферт\p{L}*|выкуп\p{L}*)"""),
    Topic.MATURITY to Regex("""(?iuU)\bпогашени\p{L}*"""),
    Topic.AMORTIZATION to Regex("""(?iuU)\bамортизаци\p{L}*"""),
)

private fun Topic.label() = when (this) {
    Topic.DIVIDEND -> "изменение дивидендов замечено"
    Topic.REPORT -> "отчёт по графику"
    Topic.OFFER -> "оферта"
    Topic.MATURITY -> "погашение"
    Topic.AMORTIZATION -> "амортизация"
    Topic.MOVE -> "движение цены"
}

/** Search the fetched page locally. A failed verification still consumes one article slot. */
internal fun eventNews(
    plan: EventScan,
    sharesEnabled: Boolean,
    feedIncomplete: Boolean,
    headlines: Map<Headline, Set<InstrumentUid>>,
    now: Instant,
    verify: (Headline) -> String,
): String {
    val triggers = plan.events
    val limitations = buildString {
        if (!sharesEnabled) append("\nКалендарь акций отключён.")
        if (plan.incomplete) append("\nПроверка неполная. Часть данных недоступна.")
    }
    if (triggers.isEmpty()) return "Нет событий для поиска по сохранённым данным." + limitations
    val recent = now.moscowDate().minusDays(2)..now.moscowDate()
    val ordered = headlines.keys.filter { it.publishedAt <= now }.sortedByDescending { it.publishedAt }
    val candidates = triggers.associateWith { event ->
        ordered.firstOrNull { item ->
            val day = item.publishedAt.moscowDate()
            event.uid in headlines.getValue(item) && when (event.topic) {
                Topic.MOVE -> day == event.date
                else -> day in recent && terms.getValue(event.topic).containsMatchIn(item.title)
            }
        }
    }
    val matched = triggers.filter { candidates[it] != null }
    val firstPerSecurity = matched.distinctBy { it.uid }
    val shown = (firstPerSecurity + matched + triggers).distinct().take(EVENT_LIMIT)
    val selected = shown.mapNotNull { candidates[it] }.distinctBy { it.id }.take(ARTICLE_LIMIT)
    return buildString {
        append("<b>События по сохранённым позициям</b>")
        append(limitations)
        for (event in shown) {
            append("\n${safeText(event.ticker)} · ${event.topic.label()} ${RuFormat.date(event.date)}")
            val index = selected.indexOf(candidates[event])
            if (index >= 0) append(" · публикация ${index + 1}")
        }
        if (shown.size < triggers.size) append("\nЕщё событий: ${triggers.size - shown.size}.")
        if (feedIncomplete) append("\nЛента Мосбиржи недоступна или неполна.")
        if (selected.isNotEmpty()) append("\nСовпадение заголовка не подтверждает событие или причину движения цены.")
        else if (!feedIncomplete || ordered.isNotEmpty()) append("\nВ доступных заголовках совпадений нет.")
        selected.forEachIndexed { index, item ->
            append("\n\n<b>Публикация ${index + 1}</b>\n")
            append(verify(item))
        }
    }
}
