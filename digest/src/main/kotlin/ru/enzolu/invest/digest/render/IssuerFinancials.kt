package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.AnnualFigures
import ru.enzolu.invest.domain.port.GroupResults
import ru.enzolu.invest.domain.port.NORNICKEL_2025
import ru.enzolu.invest.domain.port.POLYUS_FIGURES
import ru.enzolu.invest.domain.port.RUSHYDRO_2025
import ru.enzolu.invest.domain.port.MAGNIT_FIGURES
import ru.enzolu.invest.domain.port.PHOR_REPORTS
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.YandexRelease

private fun amount(current: Money, prior: Money?, units: Int, digits: Int = 1): String {
    fun format(value: Money) = RuFormat.number(value.amount.movePointLeft(units), digits)
    val value = format(current)
    if (prior == null) return value
    if (prior.isZero() || prior.isNegative()) return "$value · год назад ${format(prior)}"
    return "$value · ${RuFormat.change(Ratio.of(current - prior, prior))}"
}

private fun margin(current: Ratio, prior: Ratio?): String =
    RuFormat.percent(current) + (prior?.let { " · ${RuFormat.pp(current - it)}" } ?: "")

private fun multiple(current: BigDecimal, prior: BigDecimal?): String {
    val value = "${RuFormat.number(current, 1)}×"
    if (prior == null) return value
    val change = current - prior
    return "$value · " + (if (change.signum() > 0) "+" else "") + RuFormat.number(change, 1) + "×"
}

private fun unavailable(link: String) = "Показатели не удалось проверить.\n$link"

private fun <T : Comparable<T>> direction(label: String, current: T, previous: T) = when {
    current > previous -> "$label выросла."
    current < previous -> "$label снизилась."
    else -> "$label не изменилась."
}

private fun incomeTrend(current: Money, previous: Money) = when {
    current.isZero() -> "Чистая прибыль равна нулю."
    previous.isNegative() && !current.isNegative() -> "Убыток сменился прибылью."
    !previous.isNegative() && current.isNegative() -> "Компания получила убыток."
    current.isNegative() && current > previous -> "Убыток сократился."
    current.isNegative() && current < previous -> "Убыток вырос."
    current.isNegative() -> "Убыток не изменился."
    else -> direction("Чистая прибыль", current, previous)
}

private fun netMarginTrend(current: Ratio, previous: Ratio) = when {
    current < Ratio.ZERO && previous >= Ratio.ZERO -> "Чистая маржа стала отрицательной."
    current > Ratio.ZERO && previous <= Ratio.ZERO -> "Чистая маржа стала положительной."
    else -> direction("Чистая маржа", current, previous)
}

internal fun magnitReport(pages: ResearchPages?): String {
    val link = "<a href=\"$MAGNIT_FIGURES\">Финансовые показатели Магнита</a>"
    val rows = try { pages?.magnitFigures().orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.size != 5 || rows.zipWithNext().any { (a, b) -> b.year != a.year + 1 }) return unavailable(link)
    return buildString {
        append("<b>Магнит · MGNT · ${rows.first().year}–${rows.last().year}</b>\nСуммы в млрд ₽. Изменения год к году.")
        val last = rows.last()
        val previous = rows[rows.lastIndex - 1]
        append("\n\n<b>${last.year} к ${previous.year}</b>\n")
        append(direction("Выручка", last.revenue, previous.revenue))
        append(" " + netMarginTrend(last.netMargin, previous.netMargin))
        append(" " + direction("Долговая нагрузка", last.leverage, previous.leverage))
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            val prior = rows.getOrNull(i - 1)
            append("\n\n<b>${row.year} год</b>")
            append("\nВыручка ${amount(row.revenue, prior?.revenue, 9, 0)}")
            append("\nМаржа EBITDA ${margin(row.ebitdaMargin, prior?.ebitdaMargin)}")
            append("\nМаржа чистой прибыли ${margin(row.netMargin, prior?.netMargin)}")
            append("\nКапзатраты ${amount(row.capex, prior?.capex, 9, 0)}")
            append("\nЧистый долг / EBITDA ${multiple(row.leverage, prior?.leverage)}")
        }
        append("\n\n$link")
    }
}

internal fun phorReport(pages: ResearchPages?): String {
    val report = try { pages?.latestAnnualReport() } catch (_: Exception) { null }
        ?: return unavailable("<a href=\"$PHOR_REPORTS\">Годовые отчёты ФосАгро</a>")
    val link = "<a href=\"${report.url}\">Годовой отчёт ФосАгро за ${report.year} год</a>"
    val rows = try { pages?.annualFigures(report).orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.map { it.year } != report.years.toList()) return unavailable(link)
    return annualReport("ФосАгро · PHOR", "млн ₽", rows, link)
}

internal fun nornickelReport(pages: ResearchPages?): String {
    val link = "<a href=\"$NORNICKEL_2025\">Годовой отчёт Норникеля за 2025 год</a>"
    val rows = try { pages?.nornickelFigures().orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.map { it.year } != listOf(2024, 2025)) return unavailable(link)
    return annualReport("Норникель · GMKN", "млн долл. США", rows, link)
}

private fun annualReport(name: String, units: String, rows: List<AnnualFigures>, link: String): String {
    val last = rows.last()
    val priorYear = rows[rows.lastIndex - 1]
    return buildString {
        append("<b>$name · ${rows.first().year}–${last.year}</b>\nСуммы в $units. Долг на 31 декабря. Изменения год к году.")
        append("\n\n<b>${last.year} к ${priorYear.year}</b>\n")
        append(direction("Выручка", last.revenue, priorYear.revenue))
        append(" " + incomeTrend(last.profit, priorYear.profit))
        append(" " + direction("Долговая нагрузка", last.netDebtToEbitda, priorYear.netDebtToEbitda))
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            val prior = rows.getOrNull(i - 1)
            append("\n\n<b>${row.year} год</b>")
            append("\nВыручка ${amount(row.revenue, prior?.revenue, 6)}")
            append("\nЧистая прибыль ${amount(row.profit, prior?.profit, 6)}")
            append("\nEBITDA ${amount(row.ebitda, prior?.ebitda, 6)}")
            append("\nЧистый долг ${amount(row.netDebt, prior?.netDebt, 6)}")
            append("\nЧистый долг / EBITDA за 12 мес. ${multiple(row.netDebtToEbitda, prior?.netDebtToEbitda)}")
        }
        append("\n\n$link")
    }
}

internal fun yandexReport(pages: ResearchPages?, release: YandexRelease): String {
    val period = "${release.numeral} квартал ${release.date.year}"
    val link = "<a href=\"${escapeHtml(release.url)}\">Отчёт Яндекса за $period</a>"
    val data = try { pages?.yandexFigures(release) } catch (_: Exception) { null } ?: return unavailable(link)
    fun StringBuilder.results(value: GroupResults, prior: GroupResults?) {
        if (prior != null) {
            append("\n" + direction("Выручка", value.revenue, prior.revenue))
            append(" " + incomeTrend(value.profit, prior.profit))
        }
        append("\nВыручка ${amount(value.revenue, prior?.revenue, 9)}")
        append("\nЧистая прибыль ${amount(value.profit, prior?.profit, 9)}")
        append("\nСкорректированная EBITDA ${amount(value.adjustedEbitda, prior?.adjustedEbitda, 9)}")
        if (prior == null) append("\nНет сопоставимых данных за прошлый год.")
    }
    return buildString {
        append("<b>Яндекс · YDEX</b>\nСуммы в млрд ₽. Изменения год к году по округлённым данным.")
        append("\n\n<b>$period</b>")
        results(data.quarter, data.priorQuarter)
        data.cumulative?.let {
            append("\n\n<b>${release.date.monthValue} месяцев ${release.date.year}</b>")
            results(it, data.priorCumulative)
        }
        append("\n\n<b>На ${RuFormat.date(release.date)}</b>")
        append("\nСкорректированный чистый долг ${amount(data.adjustedNetDebt, null, 9)}")
        append("\nК скорректированной EBITDA за 4 квартала ${RuFormat.quantity(data.adjustedLeverage)}×")
        if (data.roundedDebt) append("\nСумма по округлённым компонентам отличается от итога на 0,1 млрд ₽.")
        append("\n\n$link")
    }
}

internal fun rusHydroReport(pages: ResearchPages?): String {
    val link = "<a href=\"$RUSHYDRO_2025\">Годовой отчёт РусГидро за 2025 год</a>"
    val rows = try { pages?.rusHydroFigures().orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.map { it.year } != listOf(2023, 2024, 2025)) return unavailable(link)
    val last = rows.last()
    val previous = rows[1]
    return buildString {
        append("<b>РусГидро · HYDR · 2023–2025</b>\nСуммы в млрд ₽. Изменения год к году.")
        append("\n\n<b>2025 к 2024</b>\n")
        append(incomeTrend(last.profit, previous.profit))
        append(" " + direction("Маржа EBITDA", last.ebitdaMargin, previous.ebitdaMargin))
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            val prior = rows.getOrNull(i - 1)
            append("\n\n<b>${row.year} год</b>")
            append("\nEBITDA ${amount(row.ebitda, prior?.ebitda, 9)}")
            append("\nМаржа EBITDA ${margin(row.ebitdaMargin, prior?.ebitdaMargin)}")
            append("\nЧистая прибыль ${amount(row.profit, prior?.profit, 9)}")
            append("\nЧистая маржа ${margin(row.netMargin, prior?.netMargin)}")
        }
        append("\n\n$link")
    }
}

internal fun polyusReport(pages: ResearchPages?): String {
    val link = "<a href=\"$POLYUS_FIGURES\">Показатели Полюса</a>"
    val rows = try { pages?.polyusFigures().orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.size != 3 || rows.zipWithNext().any { (a, b) -> b.year != a.year + 1 }) return unavailable(link)
    val last = rows.last()
    val previous = rows[1]
    return buildString {
        append("<b>Полюс · PLZL · ${rows.first().year}–${last.year}</b>\nИзменения год к году.")
        append("\n\n<b>${last.year} к ${previous.year}</b>\n")
        append(direction("Выручка", last.revenue, previous.revenue))
        append(when {
            last.goldThousandOunces < previous.goldThousandOunces -> " Производство золота снизилось."
            last.goldThousandOunces > previous.goldThousandOunces -> " Производство золота выросло."
            else -> " Производство золота не изменилось."
        })
        append(when {
            last.tccPerOunce < previous.tccPerOunce -> " Затраты на унцию снизились."
            last.tccPerOunce > previous.tccPerOunce -> " Затраты на унцию выросли."
            else -> " Затраты на унцию не изменились."
        })
        for (i in rows.indices.reversed()) {
            val row = rows[i]
            val prior = rows.getOrNull(i - 1)
            append("\n\n<b>${row.year} год</b>")
            append("\nВыручка, млн долл. США · ${amount(row.revenue, prior?.revenue, 6, 0)}")
            append("\nПроизводство золота, тыс. унций · ${RuFormat.number(row.goldThousandOunces.toBigDecimal(), 0)}")
            append("\nTCC, долл. США за унцию · ${amount(row.tccPerOunce, prior?.tccPerOunce, 0, 0)}")
        }
        append("\n\n$link")
    }
}
