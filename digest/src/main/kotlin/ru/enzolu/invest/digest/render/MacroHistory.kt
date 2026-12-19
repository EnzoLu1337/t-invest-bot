package ru.enzolu.invest.digest.render

import ru.enzolu.invest.domain.port.MacroEvent
import ru.enzolu.invest.domain.port.MacroKind
import ru.enzolu.invest.domain.time.moscowDate

internal fun MacroEvent.publication(): String {
    val dayText = RuFormat.date(day)
    return when (kind) {
        MacroKind.CPI -> {
            val period = "${RuFormat.date(day.minusDays(6))}–$dayText"
            """<a href="https://t.me/rosstat_official/$sourceId">Росстат</a> · ИПЦ $value% за $period"""
        }
        MacroKind.CANCELLED -> """отменены · <a href="https://t.me/minfin/$sourceId">Минфин</a>"""
        MacroKind.ANNOUNCED -> {
            val status = if (',' in value) "объявлены · ${value.replace(",", " и ")}" else "объявлен один выпуск · $value"
            """$status · <a href="https://www.moex.com/n$sourceId">Мосбиржа</a>"""
        }
    }
}

internal fun calendarHistory(events: List<MacroEvent>): String = buildString {
    append("<b>ИПЦ и аукционы ОФЗ · история публикаций</b>")
    if (events.isEmpty()) append("\nПубликаций пока нет. Обновить · /news macro")
    for (event in events) {
        append("\n\n${RuFormat.date(event.publishedAt.moscowDate())} · ")
        if (event.kind != MacroKind.CPI) append("ОФЗ · ${RuFormat.date(event.day)} · ")
        append(event.publication())
    }
}
