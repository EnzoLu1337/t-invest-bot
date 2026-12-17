package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.math.RoundingMode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AnnualFigures
import ru.enzolu.invest.domain.port.AnnualReport

private val millions = Regex("""(?:0|[1-9][0-9]{0,2}(?: [0-9]{3}){0,2}),[0-9]""")
private val multiple = Regex("""(?:0|[1-9][0-9]?),[0-9]""")

private fun Element.cells() = children().map { it.text() }

private fun List<Element>.values(label: String, pattern: Regex): List<BigDecimal>? {
    val row = singleOrNull { it.firstElementChild()?.text() == label } ?: return null
    if (row.childrenSize() != 5 || row.children().any { it.tagName() != "td" } ||
        row.select("[rowspan], [colspan]").isNotEmpty()) return null
    return row.cells().subList(1, 4).map { raw ->
        if (!pattern.matches(raw)) return null
        raw.replace(" ", "").replace(',', '.').toBigDecimal()
    }
}

private fun List<Element>.amounts(label: String) =
    values("$label, млн руб.", millions)?.map { Money(it.movePointRight(6), CurrencyCode.RUB) }

internal fun latestPhorReport(doc: Document, currentYear: Int): AnnualReport? {
    val label = Regex("""ИНТЕРАКТИВНАЯ ВЕРСИЯ (20[0-9]{2})""")
    val links = doc.select("a[href]").mapNotNull { anchor ->
        val year = label.matchEntire(anchor.text())?.groupValues?.get(1)?.toInt() ?: return@mapNotNull null
        if (year in 2025 until currentYear) year to anchor.attr("href") else null
    }
    val latest = links.maxOfOrNull { it.first } ?: return null
    val link = links.singleOrNull { it.first == latest } ?: return null
    return AnnualReport(latest).takeIf { link.second == "https://ar$latest.phosagro.ru/" }
}

internal fun phorAnnualFigures(doc: Document, report: AnnualReport): List<AnnualFigures> {
    val years = report.years
    val change = "Изменение ${report.year} к ${report.year - 1}, %"
    val table = doc.select("h2 + figure.b-table").singleOrNull {
        it.previousElementSibling()?.text() == "Основные финансовые показатели"
    } ?: return emptyList()
    // The visible year header is outside the data table. Its aria-hidden copy is removed on fetch.
    val header = table.select(".b-table__sticky-head > table > thead > tr").singleOrNull()
    if (header?.cells() != listOf("Показатель") + years.map { it.toString() } + change) return emptyList()
    val body = table.select(".b-table__content > table > tbody").singleOrNull() ?: return emptyList()
    val rows = body.children().toList()
    val dates = rows.singleOrNull { it.firstElementChild()?.tagName() == "th" } ?: return emptyList()
    if (dates.cells() != listOf("") + years.map { "31.12.$it" } + change) return emptyList()
    val split = rows.indexOf(dates)
    val income = rows.take(split)
    val debt = rows.drop(split + 1)
    val incomeLabels = income.mapNotNull { it.firstElementChild()?.text() }.toSet()
    if (debt.any { it.firstElementChild()?.text() in incomeLabels }) return emptyList()
    val revenue = income.amounts("Выручка") ?: return emptyList()
    val profit = income.amounts("Чистая прибыль") ?: return emptyList()
    val ebitda = income.amounts("EBITDA") ?: return emptyList()
    val netDebt = debt.amounts("Чистый долг") ?: return emptyList()
    val leverage = debt.values("Чистый долг / EBITDA за 12 месяцев, коэф.", multiple) ?: return emptyList()
    return years.mapIndexed { i, year ->
        if (ebitda[i].isZero() ||
            netDebt[i].amount.divide(ebitda[i].amount, 1, RoundingMode.HALF_UP) != leverage[i]) return emptyList()
        AnnualFigures(year, revenue[i], profit[i], ebitda[i], netDebt[i], leverage[i])
    }
}
