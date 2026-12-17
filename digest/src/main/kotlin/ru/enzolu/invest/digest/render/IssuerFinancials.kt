package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.GroupResults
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

internal fun magnitReport(pages: ResearchPages?): String {
    val link = "<a href=\"$MAGNIT_FIGURES\">Финансовые показатели Магнита</a>"
    val rows = try { pages?.magnitFigures().orEmpty() } catch (_: Exception) { emptyList() }
    if (rows.size != 5 || rows.zipWithNext().any { (a, b) -> b.year != a.year + 1 }) return unavailable(link)
    return buildString {
        append("<b>Магнит · MGNT · ${rows.first().year}–${rows.last().year}</b>\nСуммы в млрд ₽. Изменения год к году.")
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
    return buildString {
        append("<b>ФосАгро · PHOR · ${report.years.first}–${report.year}</b>\nСуммы в млн ₽. Долг на 31 декабря. Изменения год к году.")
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
