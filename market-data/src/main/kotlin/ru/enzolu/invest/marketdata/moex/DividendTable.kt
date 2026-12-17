package ru.enzolu.invest.marketdata.moex

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale
import org.jsoup.nodes.Document
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.DividendIssuer

private val x5Date = DateTimeFormatter.ofPattern("d MMMM uuuu 'г.'", Locale.forLanguageTag("ru"))
    .withResolverStyle(ResolverStyle.STRICT)
private val lukoilDate = DateTimeFormatter.ofPattern("d MMMM uuuu 'года'", Locale.forLanguageTag("ru"))
    .withResolverStyle(ResolverStyle.STRICT)
private val phorDate = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
private val amount = Regex("""[0-9]{1,9}([,.][0-9]{1,9})?""")

/** Bind each amount to its own record date. A duplicate invalidates even an otherwise valid row. */
internal fun dividendTable(issuer: DividendIssuer, doc: Document): Map<LocalDate, Money> {
    val result = mutableMapOf<LocalDate, Money>()
    val seen = mutableSetOf<LocalDate>()
    fun add(rawDate: String, format: DateTimeFormatter, rawAmount: String) {
        val date = try { LocalDate.parse(rawDate, format) } catch (_: DateTimeParseException) { return }
        if (!seen.add(date)) {
            result.remove(date)
            return
        }
        if (!amount.matches(rawAmount)) return
        val perShare = Money.of(rawAmount.replace(',', '.'), CurrencyCode.RUB)
        if (perShare.amount.signum() > 0) result[date] = perShare
    }

    when (issuer) {
        DividendIssuer.LKOH -> for (table in doc.select("table.ms-rteTable-default")) {
            val headers = table.select("th").eachText()
            if (headers.size != 5 || headers[2] != "Дивиденд на 1 акцию, руб." ||
                headers[4] != "Дата, на которую определяются лица, имеющие право на получение дивидендов") continue
            for (row in table.select("tbody > tr")) {
                val cells = row.children()
                if (cells.size != 5 || cells.any { it.tagName() != "td" } ||
                    !cells[0].text().matches(Regex("""20[0-9]{2}[*]*"""))) continue
                add(cells[4].text(), lukoilDate, cells[2].text())
            }
        }
        DividendIssuer.X5 -> {
            val table = doc.select("table").singleOrNull {
                val headers = it.select("thead th").map { cell -> cell.text() }
                headers.size == 6 && headers[1] == "Дата закрытия реестра" &&
                    headers[5] == "Дивиденды на одну акцию, руб."
            } ?: return emptyMap()
            for (row in table.select("tbody > tr")) {
                val cells = row.children()
                if (cells.size != 6 || cells.any { it.tagName() != "td" || it.hasAttr("rowspan") || it.hasAttr("colspan") })
                    return emptyMap()
                add(cells[1].text(), x5Date, cells[5].text())
            }
        }
        DividendIssuer.PHOR -> {
            val table = doc.select("z-table").singleOrNull {
                it.attr("title") == "История выплат дивидендов"
            } ?: return emptyMap()
            val columns = table.attr(":columns").removePrefix("['").removeSuffix("']")
                .split("', '").map { it.replace("<br />", " ").replace('\u00a0', ' ') }
            if (columns.size != 6 || columns[3] != "Размер дивидендов на 1 акцию, руб." ||
                columns[5] != "Дата списка лиц, имеющих право на получение дивидендов") return emptyMap()
            for (row in table.select("z-table-row")) {
                val cells = row.children()
                if (cells.size != 6 || cells.withIndex().any { (i, cell) ->
                        cell.tagName() != "z-table-col" || cell.attr("index") != i.toString()
                    }) return emptyMap()
                add(cells[5].text(), phorDate, cells[3].text())
            }
        }
    }
    return result
}
