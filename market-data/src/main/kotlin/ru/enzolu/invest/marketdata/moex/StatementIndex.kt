package ru.enzolu.invest.marketdata.moex

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import org.jsoup.nodes.Document
import ru.enzolu.invest.domain.port.ListedStatement
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.StatementKind

private val filingDate = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
private val x5Pdf = Regex("""https://www[.]x5[.]ru/wp-content/uploads/[^?#]+[.]pdf""", RegexOption.IGNORE_CASE)
private val phorPdf = Regex("""https://cdn[.]phosagro[.]ru/upload/[^?#]+[.]pdf""", RegexOption.IGNORE_CASE)
private val financialTab = Regex("""(?:fin|financial)-quarter-([1-4])_quartal-(20[0-9]{2})""")

/** Read index metadata only. Never follow document links or infer a calendar date from a file name. */
internal fun statementIndex(issuer: ReportIssuer, doc: Document, today: LocalDate): List<ListedStatement> {
    val result = mutableListOf<ListedStatement>()
    fun add(year: Int, months: Int, raw: String, kind: StatementKind) {
        val date = try { LocalDate.parse(raw, filingDate) } catch (_: DateTimeParseException) { return }
        if (date > YearMonth.of(year, months).atEndOfMonth() && date <= today)
            result += ListedStatement(year, months, date, kind)
    }
    when (issuer) {
        ReportIssuer.X5 -> for (section in doc.select("h2 + section.table-with-fin-result")) {
            val kind = when (section.previousElementSibling()?.text()) {
                "МСФО" -> StatementKind.IFRS
                "РСБУ" -> StatementKind.RAS
                else -> continue
            }
            val table = section.select(".table-with-fin-result__desktop > table").singleOrNull() ?: continue
            if (table.select("thead td").eachText() != listOf("Название", "Дата", "Документ")) continue
            for (row in table.select("tbody > tr")) {
                val cells = row.children()
                if (cells.size != 3 || !x5Pdf.matches(cells[2].select("a").singleOrNull()?.attr("href").orEmpty())) continue
                val title = cells[0].text()
                val year = Regex("""(20[0-9]{2}) г[.]$""").find(title)?.groupValues?.get(1)?.toInt() ?: continue
                val company = "ПАО «Корпоративный центр ИКС 5»"
                val months = when (kind) {
                    StatementKind.IFRS -> when (title) {
                        "Консолидированная финансовая отчетность $company за 1 полугодие $year г." -> 6
                        "Годовая консолидированная финансовая отчетность $company за $year г." -> 12
                        else -> continue
                    }
                    StatementKind.RAS -> when (title) {
                        "Бухгалтерская отчетность $company за 3 месяца $year г." -> 3
                        "Бухгалтерская отчетность $company за 6 месяцев $year г." -> 6
                        "Бухгалтерская отчетность $company за 9 месяцев $year г." -> 9
                        "Годовая бухгалтерская отчетность $company за $year г." -> 12
                        else -> continue
                    }
                    else -> continue
                }
                add(year, months, cells[1].text(), kind)
            }
        }
        ReportIssuer.PHOR -> for (item in doc.select("z-filelist-item[icon=pdf][date]")) {
            val tab = item.closest("z-tabs-content") ?: continue
            val match = financialTab.matchEntire(tab.id()) ?: continue
            val months = match.groupValues[1].toInt() * 3
            val year = match.groupValues[2].toInt()
            val link = item.select("z-link").singleOrNull() ?: continue
            if (!phorPdf.matches(link.attr("href"))) continue
            val interim = "Консолидированная промежуточная сокращенная финансовая отчетность за"
            val valid = when (months) {
                3 -> link.text() in setOf("Консолидированная финансовая отчетность за 1 квартал $year г.",
                    "$interim три месяца, закончившихся 31 марта $year года")
                6 -> link.text() == "$interim шесть месяцев, закончившихся 30 июня $year года"
                9 -> link.text() == "$interim девять месяцев, закончившихся 30 сентября $year года"
                12 -> link.text() == "Консолидированная финансовая отчетность за 12 месяцев $year г."
                else -> false
            }
            if (valid) add(year, months, item.attr("date"), StatementKind.CONSOLIDATED)
        }
    }
    return result.distinct()
}
