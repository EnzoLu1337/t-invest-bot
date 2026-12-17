package ru.enzolu.invest.digest.render

import ru.enzolu.invest.digest.analysis.FundamentalReview
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.time.moscowDate

private fun Ttm.label() = when (this) {
    Ttm.REVENUE -> "Выручка"
    Ttm.PROFIT -> "Прибыль"
    Ttm.EBITDA -> "EBITDA"
    Ttm.FCF -> "Свободный денежный поток"
}

private fun Ttm.change(old: Money, value: Money): String {
    if (old.isNegative() != value.isNegative()) {
        val direction = if (this == Ttm.PROFIT) {
            if (value.isNegative()) "стала отрицательной" else "стала положительной"
        } else {
            if (value.isNegative()) "стал отрицательным" else "стал положительным"
        }
        return "${label()} $direction"
    }
    val delta = Ratio.of(value - old, if (old.isNegative()) -old else old)
    return "${label()} ${RuFormat.change(delta)}"
}

internal fun fundamentalsSummary(rows: List<FundamentalReview>) = buildString {
    append("<b>Показатели акций · Т-Инвестиции</b>")
    if (rows.isEmpty()) {
        append("\nВ сохранённом портфеле и списке наблюдения нет подходящих бумаг TQBR.")
        return@buildString
    }
    append("\nЗа неделю проверено ${rows.count { it.current != null }} из ${rows.size} · TQBR.")
    append("\nДанные за последние 12 месяцев (TTM). Сравнение снимков брокера по дате проверки.")
    append("\nПорог 20 % от модуля прежнего значения. P/E дан для справки.")
    for ((index, row) in rows.withIndex()) {
        if (length > 3000) {
            append("\n\nЕщё бумаг вне сводки · ${rows.size - index}.")
            break
        }
        append("\n\n<b>${safeText(row.ticker.take(32))}</b>")
        val sample = row.current
        if (sample == null) {
            append(" · нет данных за неделю")
            continue
        }
        val data = sample.figures
        append(" · ${RuFormat.date(sample.checkedAt.moscowDate())}")
        data.pe?.let { append(" · P/E ${RuFormat.number(it, 2)}") }
        append("\n")
        when {
            row.prior == null -> append("Первая проверка")
            row.pairs.isEmpty() -> append("Нет сопоставимых данных")
            else -> {
                append("К проверке ${RuFormat.date(row.prior.checkedAt.moscowDate())}")
                append("\nСопоставлено ${row.pairs.size} из ${Ttm.entries.size}")
                if (row.changes.isEmpty()) append(" · порог не достигнут")
                for ((metric, pair) in row.changes) append("\n${metric.change(pair.first, pair.second)}")
            }
        }
        val missing = Ttm.entries - data.amounts.keys
        if (missing.isNotEmpty()) append("\nНет данных · " + missing.joinToString { it.label() })
    }
}

internal fun fundamentalEvents(rows: List<FundamentalReview>): String {
    val changed = rows.filter { it.changes.isNotEmpty() }
    if (changed.isEmpty()) return ""
    return buildString {
        append("<b>Изменения TTM у брокера</b> · /news fundamentals")
        for (row in changed.take(3)) {
            append("\n${safeText(row.ticker.take(32))} · ${row.changes.keys.joinToString { it.label() }}")
        }
        if (changed.size > 3) append("\nЕщё бумаг · ${changed.size - 3}")
    }
}
