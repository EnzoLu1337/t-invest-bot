package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.math.RoundingMode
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

private fun rub(raw: String): Money? {
    if (!billions.matches(raw)) return null
    return Money(raw.replace(" ", "").replace(',', '.').toBigDecimal().movePointRight(9), CurrencyCode.RUB)
}

private fun Element.labels() = children().map { it.text() }

private fun groupRows(tables: List<Element>, release: YandexRelease, end: String): List<List<String>>? {
    val first = release.quarter == 1
    val years = listOf(release.year.toString(), (release.year - 1).toString(), "Изменение")
    val profitLabels = setOf("Чистая прибыль", "Чистая прибыль/(убыток)")
    val summary = tables.singleOrNull { table ->
        table.selectFirst("td")?.text() == "В млрд руб." &&
            table.select("td").any { it.text() in profitLabels } &&
            table.select("td").any { it.text() == "Выручка" }
    } ?: return null
    val rows = summary.select("tbody > tr")
    val standalone = summary.select("td").none { it.text() == "Результаты Группы Яндекса" }
    val period = when (release.quarter) {
        2 -> "Шесть месяцев"
        3 -> "Девять месяцев"
        else -> "Двенадцать месяцев"
    }
    val prefix = if (standalone) listOf("") else listOf("", "")
    val headings = listOf("В млрд руб.") + prefix.drop(1) + "Три месяца, закончившиеся $end" +
        (if (first) emptyList() else listOf("$period, закончившиеся $end"))
    val columns = prefix + years + (if (first) emptyList() else years)
    if (rows.size < 7 || (standalone && rows.size > 8) || (!standalone && rows.size < 8)) return null
    if (rows[0].labels() != headings || rows[1].labels() != columns ||
        rows[0].children().takeLast(if (first) 1 else 2).any { it.attr("colspan") != "3" }) return null

    // Only the leading group block precedes segment rows with identical metric names.
    val group = rows.drop(2).take(6)
    if (!standalone && (group[2].firstElementChild()?.attr("rowspan") != "2" ||
        summary.select("td").count { it.text() == "Результаты Группы Яндекса" } != 1)) return null
    val values = group.mapIndexed { i, row ->
        val cells = row.labels()
        if (row.select("[colspan]").isNotEmpty()) return null
        if (standalone || i == 3) cells else {
            if (cells.firstOrNull() != (if (i == 2) "Результаты Группы Яндекса" else "")) return null
            cells.drop(1)
        }
    }
    val labels = if (standalone) buildList {
        add("Выручка")
        add(values[1].firstOrNull()?.takeIf { it == "Операционная прибыль" || it == "Операционная прибыль/(убыток)" }
            ?: return null)
        add("Скорректированный показатель EBITDA")
        if (values.size == 6) add("Скорректированный показатель EBITDA без учета расходов по операционной аренде")
        add(values[values.size - 2].firstOrNull()?.takeIf { it in profitLabels } ?: return null)
        add("Скорректированная чистая прибыль")
    } else listOf("Выручка", "Операционная прибыль", "Скорр. показатель EBITDA",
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

private data class Debt(val adjusted: Money, val cash: Money, val rounded: Boolean)

private fun adjustedDebt(tables: List<Element>, date: String, allowRounding: Boolean): Debt? {
    val debtLabel = "Скорректированный чистый долг"
    val table = tables.singleOrNull { it.select("td").any { cell -> cell.text() == debtLabel } } ?: return null
    val rows = table.select("tbody > tr").map { it.labels() }
    val leaseLabels = listOf("", " с правом выкупа").map {
        "Обязательства по аренде автомобилей$it и обязательства по аренде складских помещений со сроком аренды более 11 лет"
    } + "Обязательства по аренде автомобилей и ряда складских помещений"
    if (rows.size != 6 || rows.any { it.size != 2 } || rows[0] != listOf("В млрд руб.", "По состоянию на") ||
        rows[1] != listOf("", "$date г.") || rows[2][0] != "Общий долг (Долговые обязательства долгосрочные и краткосрочные)" ||
        rows[3][0] !in leaseLabels ||
        rows[4][0] != "Денежные средства и их эквиваленты и краткосрочные депозиты" || rows[5][0] != debtLabel) return null
    val debt = rub(rows[2][1]) ?: return null
    val leases = rub(rows[3][1]) ?: return null
    val cash = rub(rows[4][1].removeSurrounding("(", ")")) ?: return null
    val adjusted = rub(rows[5][1]) ?: return null
    if (!rows[4][1].startsWith('(')) return null
    val delta = (debt + leases - cash - adjusted).amount.abs()
    if (delta.signum() != 0 && (!allowRounding || delta > BigDecimal("100000000"))) return null
    return Debt(adjusted, cash, delta.signum() != 0)
}

private fun leverage(doc: Document, date: String, cash: Money): BigDecimal? {
    val text = doc.select("p").singleOrNull { it.text().contains("соотношение скорректированного чистого долга") }
        ?.text() ?: return null
    val match = Regex("Остаток денежных средств, их эквивалентов и краткосрочных депозитов на $date года составил " +
        "([0-9 ,]+) млрд рублей, а соотношение скорректированного чистого долга по состоянию на $date года " +
        "к скорректированному показателю EBITDA, рассчитанному накопленным итогом за последние четыре квартала, " +
        "составило ([0-9],[0-9]{1,3}) ?[.]").matchEntire(text) ?: return null
    if (rub(match.groupValues[1]) != cash) return null
    return match.groupValues[2].replace(',', '.').toBigDecimal()
}

internal fun yandexFigures(doc: Document, release: YandexRelease): YandexFigures? {
    val annual = release.quarter == 4
    val title = "Яндекс объявляет финансовые результаты за ${release.numeral} квартал ${release.year} года" +
        (if (annual) " и ${release.year} год" else "")
    if (doc.select("h1").singleOrNull()?.text() != title) return null
    val end = dayMonth.format(release.date)
    val date = "$end ${release.date.year}"
    val tables = doc.select("table")
    val rows = groupRows(tables, release, end) ?: return null
    val quarter = rows.results(1) ?: return null
    val cumulative = if (release.quarter == 1) null else rows.results(4) ?: return null
    val rounding = annual && doc.select("p").any {
        it.text().endsWith("Незначительные отклонения в расчете процентных изменений, итогов и промежуточных итогов " +
            "в этой и других таблицах, а также в тексте настоящего пресс-релиза объясняются округлением.")
    }
    val debt = adjustedDebt(tables, date, rounding) ?: return null
    val multiple = leverage(doc, date, debt.cash) ?: return null
    if (annual) {
        val ebitda = cumulative?.adjustedEbitda ?: return null
        if (ebitda.isZero() || debt.adjusted.amount.divide(ebitda.amount, multiple.scale(), RoundingMode.HALF_UP) != multiple)
            return null
    }
    return YandexFigures(quarter, cumulative, debt.adjusted, multiple,
        rows.results(2), if (cumulative != null) rows.results(5) else null, debt.rounded)
}
