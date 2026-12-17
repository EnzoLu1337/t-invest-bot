package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.GroupResults
import ru.enzolu.invest.domain.port.YandexFigures
import ru.enzolu.invest.domain.port.YandexRelease

private val dayMonth = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))
private val billions = Regex("""(?:0|[1-9][0-9]{0,2}(?: [0-9]{3})?),[0-9]""")
private val years = listOf("2026", "2025", "Изменение")

private fun rub(raw: String): Money? {
    if (!billions.matches(raw)) return null
    return Money(raw.replace(" ", "").replace(',', '.').toBigDecimal().movePointRight(9), CurrencyCode.RUB)
}

private fun Element.labels() = children().map { it.text() }

private fun groupRows(tables: List<Element>, release: YandexRelease, end: String): List<List<String>>? {
    val first = release == YandexRelease.Q1
    val summary = tables.singleOrNull { table ->
        if (first) table.selectFirst("td")?.text() == "В млрд руб." &&
            table.select("td").any { it.text() == "Чистая прибыль/(убыток)" } &&
            table.select("td").any { it.text() == "Выручка" }
        else table.select("td").any { it.text() == "Результаты Группы Яндекса" }
    } ?: return null
    val rows = summary.select("tbody > tr")
    val quarter = "Три месяца, закончившиеся $end"
    val period = if (release == YandexRelease.Q2) "Шесть месяцев" else "Девять месяцев"
    val headings = if (first) listOf("В млрд руб.", quarter)
        else listOf("В млрд руб.", "", quarter, "$period, закончившиеся $end")
    val columns = if (first) listOf("") + years else listOf("", "") + years + years
    if (rows.size < (if (first) 7 else 8) || rows[0].labels() != headings || rows[1].labels() != columns ||
        rows[0].children().takeLast(if (first) 1 else 2).any { it.attr("colspan") != "3" }) return null

    // Only the leading group block precedes segment rows with identical metric names.
    val group = rows.drop(2).take(if (first) 5 else 6)
    if (first && rows.size != 7) return null
    if (!first && (group[2].firstElementChild()?.attr("rowspan") != "2" ||
        summary.select("td").count { it.text() == "Результаты Группы Яндекса" } != 1)) return null
    val values = group.mapIndexed { i, row ->
        val cells = row.labels()
        if (row.select("[colspan]").isNotEmpty()) return null
        if (first || i == 3) cells else {
            if (cells.firstOrNull() != (if (i == 2) "Результаты Группы Яндекса" else "")) return null
            cells.drop(1)
        }
    }
    val labels = if (first) listOf("Выручка", "Операционная прибыль", "Скорректированный показатель EBITDA",
        "Чистая прибыль/(убыток)", "Скорректированная чистая прибыль")
    else listOf("Выручка", "Операционная прибыль", "Скорр. показатель EBITDA",
        "Рентабельность скорр. показателя EBITDA", "Чистая прибыль", "Скорректированная чистая прибыль")
    if (values.map { it.firstOrNull() } != labels || values.any { it.size != (if (first) 4 else 7) }) return null
    return values
}

private fun List<List<String>>.results(column: Int): GroupResults? {
    val profit = this[size - 2][column]
    val income = if (profit.startsWith('(') && profit.endsWith(')'))
        rub(profit.substring(1, profit.lastIndex))?.let { -it } else rub(profit)
    return GroupResults(
        rub(this[0][column]) ?: return null,
        income ?: return null,
        rub(this[2][column]) ?: return null,
    )
}

private fun adjustedDebt(tables: List<Element>, release: YandexRelease, date: String): Pair<Money, Money>? {
    val debtLabel = "Скорректированный чистый долг"
    val table = tables.singleOrNull { it.select("td").any { cell -> cell.text() == debtLabel } } ?: return null
    val rows = table.select("tbody > tr").map { it.labels() }
    val option = if (release == YandexRelease.Q3) " с правом выкупа" else ""
    if (rows.size != 6 || rows.any { it.size != 2 } || rows[0] != listOf("В млрд руб.", "По состоянию на") ||
        rows[1] != listOf("", "$date г.") || rows[2][0] != "Общий долг (Долговые обязательства долгосрочные и краткосрочные)" ||
        rows[3][0] != "Обязательства по аренде автомобилей$option и обязательства по аренде складских помещений со сроком аренды более 11 лет" ||
        rows[4][0] != "Денежные средства и их эквиваленты и краткосрочные депозиты" || rows[5][0] != debtLabel) return null
    val debt = rub(rows[2][1]) ?: return null
    val leases = rub(rows[3][1]) ?: return null
    val cash = rub(rows[4][1].removeSurrounding("(", ")")) ?: return null
    val adjusted = rub(rows[5][1]) ?: return null
    if (!rows[4][1].startsWith('(') || debt + leases - cash != adjusted) return null
    return adjusted to cash
}

private fun leverage(doc: Document, date: String, cash: Money): BigDecimal? {
    val text = doc.select("p").singleOrNull { it.text().contains("соотношение скорректированного чистого долга") }
        ?.text() ?: return null
    val match = Regex("Остаток денежных средств, их эквивалентов и краткосрочных депозитов на $date года составил " +
        "([0-9 ,]+) млрд рублей, а соотношение скорректированного чистого долга по состоянию на $date года " +
        "к скорректированному показателю EBITDA, рассчитанному накопленным итогом за последние четыре квартала, " +
        "составило ([0-9],[0-9]{1,3})[.]").matchEntire(text) ?: return null
    if (rub(match.groupValues[1]) != cash) return null
    return match.groupValues[2].replace(',', '.').toBigDecimal()
}

internal fun yandexFigures(doc: Document, release: YandexRelease): YandexFigures? {
    val title = "Яндекс объявляет финансовые результаты за ${release.numeral} квартал ${release.date.year} года"
    if (doc.select("h1").singleOrNull()?.text() != title) return null
    val end = dayMonth.format(release.date)
    val date = "$end ${release.date.year}"
    val tables = doc.select("table")
    val rows = groupRows(tables, release, end) ?: return null
    val quarter = rows.results(1) ?: return null
    val cumulative = if (release == YandexRelease.Q1) null else rows.results(4) ?: return null
    val (debt, cash) = adjustedDebt(tables, release, date) ?: return null
    return YandexFigures(quarter, cumulative, debt, leverage(doc, date, cash) ?: return null,
        rows.results(2), if (cumulative != null) rows.results(5) else null)
}
