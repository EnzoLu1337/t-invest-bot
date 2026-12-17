package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.math.RoundingMode
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.AnnualFigures
import ru.enzolu.invest.domain.port.PolyusYear
import ru.enzolu.invest.domain.port.RusHydroYear

// Match the complete static chart payload, including exactly one dataset and one set of year labels.
private val annualChart = Regex(
    """\{"datasets":\[\{"data":\[([1-9][0-9]{0,6},[1-9][0-9]{0,6},[1-9][0-9]{0,6})],""" +
        """"type":"bar","theme":"[a-z0-9]+"}],"type":"bar","labels":\[(20[0-9]{2},20[0-9]{2},20[0-9]{2})],""" +
        """"showDataLabels":true,"showLabel":true}""",
)

internal fun polyusFigures(doc: Document, currentYear: Int): List<PolyusYear> {
    val title = doc.select("h2.dashboard__title").singleOrNull()?.text() ?: return emptyList()
    val year = Regex("Показатели и результаты за (20[0-9]{2}) год").matchEntire(title)
        ?.groupValues?.get(1)?.toInt() ?: return emptyList()
    if (year !in 2025 until currentYear) return emptyList()
    val years = year - 2..year
    val cards = doc.select(".text-four-charts__charts").singleOrNull()?.select(".text-four-charts__chart")
        ?: return emptyList()
    fun series(label: String): List<Int>? {
        val card = cards.singleOrNull { it.select("h3.bar-chart-card__title").singleOrNull()?.text() == label }
            ?: return null
        val match = annualChart.matchEntire(card.attr("data-chart")) ?: return null
        if (match.groupValues[2] != years.joinToString(",")) return null
        return match.groupValues[1].split(',').map { it.toInt() }
    }
    val revenue = series("Выручка, млн долл") ?: return emptyList()
    val gold = series("Общий объем производства золота, тыс. унций") ?: return emptyList()
    val cost = series("ТСС, долл/унция") ?: return emptyList()
    return years.mapIndexed { i, y ->
        PolyusYear(y, Money(revenue[i].toBigDecimal().movePointRight(6), CurrencyCode.USD),
            gold[i], Money(cost[i].toBigDecimal(), CurrencyCode.USD))
    }
}

private fun Element.cells() = children().map { it.text() }

private fun Element.series(name: String, count: Int, pattern: Regex): List<BigDecimal>? {
    val row = select("tbody > tr").singleOrNull { it.firstElementChild()?.text() == name } ?: return null
    if (row.childrenSize() != count + 2 || row.children().any { it.tagName() != "td" } ||
        row.select("[rowspan], [colspan]").isNotEmpty()) return null
    // The last column is a relative change, not an observation.
    return row.cells().drop(1).take(count).map {
        if (!pattern.matches(it)) return null
        it.removeSuffix("x").replace(" ", "").replace(',', '.').toBigDecimal()
    }
}

internal fun nornickelFigures(doc: Document): List<AnnualFigures> {
    val figure = doc.select("figure.b-table").singleOrNull {
        it.select("figcaption").singleOrNull()?.text()?.replace(" ,", ",") ==
            "Ключевые показатели, млн долл. США, если не указано иное"
    } ?: return emptyList()
    val header = figure.select(".b-table__sticky-head > table > thead > tr").singleOrNull()
    if (header?.cells() != listOf("Показатель", "2024", "2025", "Изменение")) return emptyList()
    val table = figure.select(".b-table__content > table").singleOrNull() ?: return emptyList()
    table.select("tbody > tr > td:first-child .tooltip").remove()
    val millions = Regex("""(?:0|[1-9][0-9]{0,2}(?: [0-9]{3}){0,2})""")
    fun amounts(name: String) = table.series(name, 2, millions)?.map {
        Money(it.movePointRight(6), CurrencyCode.USD)
    }
    val revenue = amounts("Выручка") ?: return emptyList()
    val profit = amounts("Чистая прибыль") ?: return emptyList()
    val ebitda = amounts("EBITDA") ?: return emptyList()
    val debt = amounts("Чистый долг") ?: return emptyList()
    val leverage = table.series("Чистый долг / 12M EBITDA", 2, Regex("[0-9],[0-9]x")) ?: return emptyList()
    return (2024..2025).mapIndexed { i, year ->
        if (ebitda[i].isZero() ||
            debt[i].amount.divide(ebitda[i].amount, 1, RoundingMode.HALF_UP) != leverage[i]) return emptyList()
        AnnualFigures(year, revenue[i], profit[i], ebitda[i], debt[i], leverage[i])
    }
}

internal fun rusHydroFigures(doc: Document): List<RusHydroYear> {
    if (doc.select(".header__title").singleOrNull()?.text() != "Годовой отчет 2025") return emptyList()
    val title = doc.select("h4").singleOrNull { it.text() == "Показатели прибыли" } ?: return emptyList()
    val table = title.parent()?.nextElementSibling()?.select("table.table__data")?.singleOrNull() ?: return emptyList()
    if (table.select("thead > tr").singleOrNull()?.cells() !=
        listOf("Показатель", "2023", "2024", "2025", "2025/ 2024, %")) return emptyList()
    val decimal = Regex("-?(?:0|[1-9][0-9]{0,2}),[0-9]")
    fun amounts(label: String) = table.series("$label, млрд руб.", 3, decimal)?.map {
        Money(it.movePointRight(9), CurrencyCode.RUB)
    }
    fun margins(label: String) = table.series("Рентабельность по $label, %", 3, decimal)?.map {
        Ratio(it.movePointLeft(2))
    }
    val ebitda = amounts("EBITDA") ?: return emptyList()
    val profit = amounts("Чистая прибыль/убыток") ?: return emptyList()
    val operating = margins("EBITDA") ?: return emptyList()
    val net = margins("чистой прибыли") ?: return emptyList()
    return (2023..2025).mapIndexed { i, year ->
        if (ebitda[i].amount.signum() != operating[i].value.signum() ||
            profit[i].amount.signum() != net[i].value.signum()) return emptyList()
        RusHydroYear(year, ebitda[i], operating[i], profit[i], net[i])
    }
}
