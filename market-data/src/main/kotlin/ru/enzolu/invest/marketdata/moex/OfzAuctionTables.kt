package ru.enzolu.invest.marketdata.moex

import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.jsoup.nodes.Element
import ru.enzolu.invest.domain.port.BidWindow
import ru.enzolu.invest.domain.port.OfzAuction

private val placementDate = DateTimeFormatter.ofPattern("d MMMM uuuu 'г.'", Locale.forLanguageTag("ru"))
private val registration = Regex("""(\d{5})RMFS от \d{2}\.\d{2}\.\d{4}""")

private const val TIME = """((?:[01]\d|2[0-3]):[0-5]\d)"""
private val tradingHours = Regex(
    """Время проведения торгов ?: период сбора заявок: $TIME - $TIME; """ +
        """период удовлетворения заявок: $TIME - $TIME\."""
)

private fun bidWindow(text: String): BidWindow? {
    val match = tradingHours.matchEntire(text) ?: return null
    val (start, end, allocation, close) = match.groupValues.drop(1).map(LocalTime::parse)
    if (start >= end || end > allocation || allocation >= close) return null
    return BidWindow(start, end)
}

/** One complete issuer table per announced issue. Table order can differ from title order. */
internal fun parseOfzTables(body: Element, date: LocalDate, issues: Set<String>): OfzAuction? {
    val tables = body.select("table")
    if (issues.size !in 1..2 || tables.size != issues.size) return null
    val remaining = issues.toMutableSet()
    val bids = mutableMapOf<String, BidWindow>()
    for (table in tables) {
        val fields = mutableMapOf<String, String>()
        for (row in table.select("tr")) {
            val cells = row.children()
            if (cells.size != 2 || cells.any { it.tagName() != "td" }) return null
            if (fields.put(cells[0].text(), cells[1].text()) != null) return null
        }
        if (fields["Наименование Эмитента"] != "Министерство финансов Российской Федерации") return null
        val dates = listOfNotNull(fields["Дата начала размещения"], fields["Дата проведения аукциона"])
        if (dates.singleOrNull() != date.format(placementDate)) return null
        val record = fields["Государственный регистрационный номер выпуска"] ?: return null
        val id = registration.matchEntire(record)?.groupValues?.get(1) ?: return null
        if (!remaining.remove(id) || !fields["Торговый код"].orEmpty().matches(Regex("SU${id}RMFS[0-9]"))) return null
        val mode = fields["Информация о размещении (Режим торгов, форма размещения)"] ?: return null
        if ("\"Размещение: Аукцион\"" !in mode || !mode.endsWith("BoardId: PACT (Расчеты: Рубль)")) return null
        fields["Время проведения торгов"]?.let(::bidWindow)?.let { bids[id] = it }
    }
    if (remaining.isNotEmpty()) return null
    return OfzAuction(bids)
}
