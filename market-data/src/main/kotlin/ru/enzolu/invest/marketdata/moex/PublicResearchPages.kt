package ru.enzolu.invest.marketdata.moex

import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.RateRow
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.RateTable
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.MOSCOW

class PublicResearchPages(
    builder: RestClient.Builder, moexBuilder: RestClient.Builder, private val clock: Clock,
) : ResearchPages {
    private val moex = moexBuilder.build()
    private val rest = builder.build()
    private val minute = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    private val shortDate = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
    private val longDate = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
        .withResolverStyle(ResolverStyle.STRICT)
    private val heading = Regex("""^Центральный банк Российской Федерации установил с (\d{2}\.\d{2}\.\d{4}) следующие курсы иностранных валют к рублю(?: .*)?$""")
    private val caption = Regex("""^ЦБ РФ - Банк России - курсы всех валют на (\d{1,2} [а-я]+ \d{4}) года$""")

    private fun RestClient.fetch(url: String, encoding: String = "UTF-8"): Document {
        val bytes = get().uri(url).exchange { _, response ->
            require(response.statusCode.is2xxSuccessful)
            response.body.readNBytes(2_000_001).also { require(it.size <= 2_000_000) }
        }
        val html = charset(encoding).newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        return Jsoup.parse(html).apply {
            select("script,style,noscript,template,iframe,svg,form,[hidden],[aria-hidden=true]").remove()
        }
    }

    override fun keyDecision(): FetchedPage? {
        val lead = rest.fetch(KEY_DECISION).select("p").map { it.text() }
            .firstOrNull { it.startsWith("Совет директоров Банка России ") } ?: return null
        val end = lead.indexOf("годовых.")
        if (end < 0 || end + "годовых.".length > 300) return null
        return FetchedPage(KEY_DECISION, lead.take(end + "годовых.".length), clock.instant())
    }

    override fun keyTable(): FetchedPage? {
        val table = rest.fetch(KEY_TABLE).select("table.data")
            .singleOrNull { it.select("th").eachText() == listOf("Дата", "Ставка") } ?: return null
        val rows = table.select("tr").filter { it.select("td").size == 2 }
        val dates = rows.map { LocalDate.parse(it.select("td").first()!!.text(), shortDate) }
        if (dates.isEmpty() || dates.zipWithNext().any { (a, b) -> a <= b }) return null
        return FetchedPage(KEY_TABLE, rows.first().text(), clock.instant())
    }

    override fun mirror(item: Headline): FetchedPage? {
        if (item.id <= 0 || item.publishedAt > clock.instant()) return null
        val url = "https://www.moex.com/n${item.id}"
        val doc = moex.fetch(url)
        if (doc.select("h1.news_title").singleOrNull()?.text() != item.title ||
            doc.select(".news_date").singleOrNull()?.text() != minute.format(item.publishedAt)) return null
        val body = doc.select(".news_text").singleOrNull()?.text()?.takeIf { it.isNotBlank() } ?: return null
        return FetchedPage(url, body, clock.instant())
    }

    override fun rates(source: RateSource): RateTable? {
        val official = source == RateSource.CBR
        val doc = rest.fetch(source.url, if (official) "UTF-8" else "windows-1251")
        val table = doc.select(if (official) "h2 + .table-wrapper table.data" else "table.karramba")
            .filter { official || caption.matches(it.select("caption").text()) }.singleOrNull() ?: return null
        val dateText = if (official) {
            if (table.select("th").eachText() != listOf("Цифр. код", "Букв. код", "Единиц", "Валюта", "Курс")) return null
            val title = table.closest(".table-wrapper")?.previousElementSibling()?.text() ?: return null
            heading.matchEntire(title)?.groupValues?.get(1)
        } else {
            if (table.select("thead th").eachText() != listOf("Код", "Валюта", "Кол-во", "Курс", "Изменение")) return null
            caption.matchEntire(table.select("caption").text())?.groupValues?.get(1)
        } ?: return null
        val date = try { LocalDate.parse(dateText, if (official) shortDate else longDate) }
            catch (_: java.time.format.DateTimeParseException) { return null }
        val rows = table.select("tr").mapNotNull { tr ->
            val cells = tr.select("td").map { it.text() }
            if (cells.size != 5) return@mapNotNull null
            val code = cells[if (official) 1 else 0]
            val raw = cells[if (official) 4 else 3]
            if (code !in setOf("USD", "EUR", "CNY") || cells[2] != "1" ||
                !raw.matches(Regex("""[0-9]{1,5}(?:,[0-9]{1,4})?""")) ||
                raw.replace(',', '.').toBigDecimal().signum() <= 0) return@mapNotNull null
            RateRow(code, raw, tr.text())
        }
        return RateTable(FetchedPage(source.url, table.text(), clock.instant()), date, rows)
    }
}
