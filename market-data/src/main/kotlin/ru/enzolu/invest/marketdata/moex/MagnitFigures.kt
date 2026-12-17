package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.math.RoundingMode
import org.jsoup.nodes.Document
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.MagnitYear

private val amount = Regex("""(?:0|[1-9][0-9]{0,2}(?: [0-9]{3})?)""")
private val percent = Regex("""-?(?:0|[1-9][0-9]?),[0-9]""")
private val multiple = Regex("""(?:0|[1-9][0-9]?),[0-9]x""")

internal fun magnitFigures(doc: Document, currentYear: Int): List<MagnitYear> {
    val table = doc.select("h3 + z-table").singleOrNull {
        it.previousElementSibling()?.text() == "Финансовые показатели"
    } ?: return emptyList()
    val columns = table.attr(":columns")
    val last = Regex("""'(20[0-9]{2})']$""").find(columns)?.groupValues?.get(1)?.toInt() ?: return emptyList()
    if (last !in 2025 until currentYear) return emptyList()
    val magnitYears = last - 4..last
    val headers = listOf("Показатель") + magnitYears.map { it.toString() }
    if (columns != headers.joinToString(", ", "[", "]") { "'$it'" }) return emptyList()
    val rows = table.select("z-table-row").map { row ->
        val cells = row.children()
        if (cells.size != headers.size || cells.withIndex().any { (index, cell) ->
                cell.tagName() != "z-table-col" || cell.attr("index") != index.toString()
            }) return emptyList()
        cells.map { it.text() }
    }
    fun values(name: String, pattern: Regex): List<BigDecimal>? {
        val cells = rows.singleOrNull { it.first() == name } ?: return null
        return cells.drop(1).map {
            if (!pattern.matches(it)) return null
            it.removeSuffix("x").replace(" ", "").replace(',', '.').toBigDecimal()
        }
    }
    fun amounts(name: String) = values("$name, млрд руб.", amount)?.map {
        Money(it.movePointRight(9), CurrencyCode.RUB)
    }
    fun ratios(name: String) = values("$name, %", percent)?.map { Ratio(it.movePointLeft(2)) }

    val revenue = amounts("Выручка") ?: return emptyList()
    val growth = ratios("Рост выручки год к году") ?: return emptyList()
    val ebitda = ratios("Маржа EBITDA") ?: return emptyList()
    val net = ratios("Маржа чистой прибыли") ?: return emptyList()
    val capex = amounts("Капитальные затраты") ?: return emptyList()
    val leverage = values("Чистый долг / EBITDA", multiple) ?: return emptyList()
    return magnitYears.mapIndexed { i, year ->
        if (revenue[i].isZero()) return emptyList()
        if (i > 0) {
            val previous = revenue[i - 1]
            val change = Ratio.of(revenue[i] - previous, previous).toPercent().setScale(1, RoundingMode.HALF_EVEN)
            if (change.compareTo(growth[i].toPercent()) != 0) return emptyList()
        }
        MagnitYear(year, revenue[i], ebitda[i], net[i], capex[i], leverage[i])
    }
}
