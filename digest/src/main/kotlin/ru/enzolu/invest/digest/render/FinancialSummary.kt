package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.digest.analysis.FinancialMonitor
import ru.enzolu.invest.digest.analysis.FinancialUpdate
import ru.enzolu.invest.digest.analysis.UpdateKind
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.AnnualReport
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.Issuer
import ru.enzolu.invest.domain.port.MAGNIT_FIGURES
import ru.enzolu.invest.domain.port.NORNICKEL_2025
import ru.enzolu.invest.domain.port.POLYUS_FIGURES
import ru.enzolu.invest.domain.port.RUSHYDRO_2025
import ru.enzolu.invest.domain.port.YandexRelease
import ru.enzolu.invest.domain.time.moscowDate

internal fun Indicator.label() = when (this) {
    Indicator.REVENUE -> "Выручка"
    Indicator.PROFIT -> "Чистая прибыль"
    Indicator.EBITDA -> "EBITDA"
    Indicator.ADJUSTED_EBITDA -> "Скорректированная EBITDA"
    Indicator.NET_DEBT -> "Чистый долг"
    Indicator.LEVERAGE -> "Чистый долг / EBITDA"
    Indicator.EBITDA_MARGIN -> "Маржа EBITDA"
    Indicator.NET_MARGIN -> "Чистая маржа"
    Indicator.GOLD_THOUSAND_OZ -> "Производство золота"
    Indicator.TCC_PER_OZ -> "Затраты на унцию"
}

internal fun Indicator.format(value: BigDecimal, issuer: Issuer) = when (this) {
    Indicator.EBITDA_MARGIN, Indicator.NET_MARGIN -> RuFormat.percent(Ratio(value))
    Indicator.LEVERAGE -> RuFormat.quantity(value) + "×"
    Indicator.GOLD_THOUSAND_OZ -> RuFormat.quantity(value) + " тыс. унций"
    Indicator.TCC_PER_OZ -> RuFormat.quantity(value) + " $"
    else -> RuFormat.quantity(value.movePointLeft(6)) + if (issuer.currency == CurrencyCode.RUB) " млн ₽" else " млн $"
}

internal fun FinancialObservation.reportLink(): String {
    val end = period
    val release = if (issuer == Issuer.YDEX) YandexRelease(end.year, end.monthValue / 3) else null
    val source = when (issuer) {
        Issuer.MGNT -> MAGNIT_FIGURES
        Issuer.PLZL -> POLYUS_FIGURES
        Issuer.PHOR -> AnnualReport(end.year).url
        Issuer.YDEX -> requireNotNull(release).url
        Issuer.GMKN -> NORNICKEL_2025
        Issuer.HYDR -> RUSHYDRO_2025
    }
    val period = if (release != null) "${release.numeral} кв. ${end.year}" else "${end.year} год"
    return "<a href=\"${escapeHtml(source)}\">${issuer} · $period</a>"
}

private fun FinancialUpdate.title(): String {
    val status = when (kind) {
        UpdateKind.FIRST -> "Первая проверка"
        UpdateKind.NEW_PERIOD -> "Новый период"
        UpdateKind.REVISION -> "Пересмотр"
        UpdateKind.UNCHANGED -> "Без новых изменений"
    }
    return "${current.reportLink()} · $status"
}

internal fun financialSummary(updates: Map<Issuer, FinancialUpdate>) = buildString {
    append("<b>Существенные изменения · еженедельная проверка</b>")
    append("\nПорог от 20 % по суммам и объёмам, 2 п.п. по марже, 0,5× по долговой нагрузке.")
    append("\nТакже учитывается переход прибыли или чистой маржи через ноль.")
    for (issuer in Issuer.entries.sortedByDescending { updates[it]?.trigger == true }) {
        val update = updates[issuer]
        if (update == null) {
            append("\n\n$issuer · нет свежих данных")
            continue
        }
        append("\n\n${update.title()}")
        append("\nПроверено ${RuFormat.date(update.current.checkedAt.moscowDate())}")
        if (update.kind == UpdateKind.REVISION) {
            append(" · к проверке ${RuFormat.date(requireNotNull(update.previous).checkedAt.moscowDate())}")
        } else append(" · год к году")
        if (update.comparison.values.all { it.prior == null }) append("\nНет сопоставимых данных.")
        else if (update.significant.isEmpty()) append("\nПороги не достигнуты.")
        for ((metric, reading) in update.significant.toSortedMap()) {
            append("\n${metric.label()} ${metric.format(requireNotNull(reading.prior), issuer)} → ${metric.format(reading.value, issuer)}")
        }
    }
}

internal fun FinancialMonitor.eventSummary(at: Instant, digest: Boolean = false): String {
    val updates = stored(at).values.filter { it.trigger }
    if (updates.isEmpty()) return ""
    return buildString {
        append("<b>Изменения в отчётах за неделю</b>")
        if (!digest) append(" · /news changes")
        for (update in updates) {
            append("\n${update.title()} · ${update.significant.keys.sorted().joinToString { it.label() }}")
        }
    }
}
