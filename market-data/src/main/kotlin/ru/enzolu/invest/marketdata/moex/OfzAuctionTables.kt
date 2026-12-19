package ru.enzolu.invest.marketdata.moex

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.jsoup.nodes.Element

private val placementDate = DateTimeFormatter.ofPattern("d MMMM uuuu 'г.'", Locale.forLanguageTag("ru"))
private val registration = Regex("""(\d{5})RMFS от \d{2}\.\d{2}\.\d{4}""")

/** One complete issuer table per announced issue. Table order can differ from title order. */
internal fun matchesOfzTables(body: Element, date: LocalDate, issues: Set<String>): Boolean {
    val tables = body.select("table")
    if (issues.size !in 1..2 || tables.size != issues.size) return false
    val remaining = issues.toMutableSet()
    for (table in tables) {
        val fields = mutableMapOf<String, String>()
        for (row in table.select("tr")) {
            val cells = row.children()
            if (cells.size != 2 || cells.any { it.tagName() != "td" }) return false
            if (fields.put(cells[0].text(), cells[1].text()) != null) return false
        }
        if (fields["Наименование Эмитента"] != "Министерство финансов Российской Федерации") return false
        val dates = listOfNotNull(fields["Дата начала размещения"], fields["Дата проведения аукциона"])
        if (dates.singleOrNull() != date.format(placementDate)) return false
        val record = fields["Государственный регистрационный номер выпуска"] ?: return false
        val id = registration.matchEntire(record)?.groupValues?.get(1) ?: return false
        if (!remaining.remove(id) || !fields["Торговый код"].orEmpty().matches(Regex("SU${id}RMFS[0-9]"))) return false
        val mode = fields["Информация о размещении (Режим торгов, форма размещения)"] ?: return false
        if ("\"Размещение: Аукцион\"" !in mode || !mode.endsWith("BoardId: PACT (Расчеты: Рубль)")) return false
    }
    return remaining.isEmpty()
}
