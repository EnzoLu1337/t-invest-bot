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

private class FinancialChanges {
    private val risks = mutableListOf<String>()
    private val improvements = mutableListOf<String>()
    private val unchanged = mutableListOf<String>()

    fun metric(label: String, change: Int, lowerIsBetter: Boolean = false) {
        if (change == 0) {
            unchanged += label
            return
        }
        val name = label.replaceFirstChar(Char::uppercase)
        val text = if (change > 0) "$name выросла." else "$name снизилась."
        val improved = if (lowerIsBetter) change < 0 else change > 0
        if (improved) improvements += text else risks += text
    }

    fun income(current: Money, previous: Money) {
        val change = current.compareTo(previous)
        when {
            current.isZero() && change > 0 -> improvements += "Чистая прибыль равна нулю."
            current.isZero() && change < 0 -> risks += "Чистая прибыль равна нулю."
            current.isNegative() && !previous.isNegative() -> risks += "Компания получила убыток."
            current.isNegative() && change > 0 -> {
                risks += "За период сохранился чистый убыток."
                improvements += "Убыток сократился."
            }
            current.isNegative() -> risks += if (change < 0) "Убыток вырос." else "Убыток не изменился."
            previous.isNegative() -> improvements += "Убыток сменился прибылью."
            else -> metric("чистая прибыль", change)
        }
    }

    fun netMargin(current: Ratio, previous: Ratio) {
        when {
            current < Ratio.ZERO && previous >= Ratio.ZERO -> risks += "Чистая маржа стала отрицательной."
            current > Ratio.ZERO && previous <= Ratio.ZERO -> improvements += "Чистая маржа стала положительной."
            else -> {
                if (current < Ratio.ZERO && current >= previous) risks += "Чистая маржа остаётся отрицательной."
                metric("чистая маржа", current.compareTo(previous))
            }
        }
    }

    fun debt(current: Money, previous: Money) {
        when {
            current > previous -> risks += "Чистый долг вырос."
            current < previous -> improvements += "Чистый долг снизился."
            else -> unchanged += "чистый долг"
        }
    }

    fun production(current: Int, previous: Int) {
        when {
            current < previous -> risks += "Производство золота снизилось."
            current > previous -> improvements += "Производство золота выросло."
            else -> unchanged += "производство золота"
        }
    }

    fun unitCost(current: Money, previous: Money) {
        when {
            current > previous -> risks += "Затраты на унцию выросли."
            current < previous -> improvements += "Затраты на унцию снизились."
            else -> unchanged += "затраты на унцию"
        }
    }

    fun render() = buildString {
        if (risks.isNotEmpty()) append("\n<b>Риски</b>\n${risks.joinToString(" ")}")
        if (improvements.isNotEmpty()) append("\n<b>Положительные изменения</b>\n${improvements.joinToString(" ")}")
        if (unchanged.isNotEmpty()) {
            append("\n<b>Без изменений</b>\n")
            append(unchanged.joinToString(", ").replaceFirstChar(Char::uppercase))
        }
    }
}

private fun StringBuilder.changes(compare: FinancialChanges.() -> Unit) {
    append(FinancialChanges().apply(compare).render())
}

internal fun magnitReport(pages: ResearchPages?): String {
    val link = "<a href=\"$MAGNIT_FIGURES\">Финансовые показатели Магнита</a>"
    val rows = try { pages?.magnitFigures().orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.size != 5 || rows.zipWithNext().any { (a, b) -> b.year != a.year + 1 }) return unavailable(link)
    return buildString {
        append("<b>Магнит · MGNT · ${rows.first().year}–${rows.last().year}</b>\nСуммы в млрд ₽. Изменения год к году.")
        val last = rows.last()
        val previous = rows[rows.lastIndex - 1]
        append("\n\n<b>${last.year} к ${previous.year}</b>")
        changes {
            metric("выручка", last.revenue.compareTo(previous.revenue))
            metric("маржа EBITDA", last.ebitdaMargin.compareTo(previous.ebitdaMargin))
            netMargin(last.netMargin, previous.netMargin)
            metric("долговая нагрузка", last.leverage.compareTo(previous.leverage), lowerIsBetter = true)
        }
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
        append("\n\n<b>${last.year} к ${priorYear.year}</b>")
        changes {
            metric("выручка", last.revenue.compareTo(priorYear.revenue))
            income(last.profit, priorYear.profit)
            metric("EBITDA", last.ebitda.compareTo(priorYear.ebitda))
            debt(last.netDebt, priorYear.netDebt)
            metric("долговая нагрузка", last.netDebtToEbitda.compareTo(priorYear.netDebtToEbitda), lowerIsBetter = true)
        }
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
            changes {
                metric("выручка", value.revenue.compareTo(prior.revenue))
                income(value.profit, prior.profit)
                metric("скорректированная EBITDA", value.adjustedEbitda.compareTo(prior.adjustedEbitda))
            }
            append("\n")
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
        append("\n\n<b>2025 к 2024</b>")
        changes {
            income(last.profit, previous.profit)
            metric("EBITDA", last.ebitda.compareTo(previous.ebitda))
            metric("маржа EBITDA", last.ebitdaMargin.compareTo(previous.ebitdaMargin))
            netMargin(last.netMargin, previous.netMargin)
        }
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
        append("\n\n<b>${last.year} к ${previous.year}</b>")
        changes {
            metric("выручка", last.revenue.compareTo(previous.revenue))
            production(last.goldThousandOunces, previous.goldThousandOunces)
            unitCost(last.tccPerOunce, previous.tccPerOunce)
        }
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
