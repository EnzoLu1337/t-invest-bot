package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.springframework.web.client.RestClient
import org.w3c.dom.Element
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AnnualFigures
import ru.enzolu.invest.domain.port.AnnualReport
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.port.CalendarSource
import ru.enzolu.invest.domain.port.DividendIssuer
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.INTERFAX_BUSINESS
import ru.enzolu.invest.domain.port.InterfaxArticle
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.ListedStatement
import ru.enzolu.invest.domain.port.MAGNIT_FIGURES
import ru.enzolu.invest.domain.port.MagnitYear
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.NORNICKEL_2025
import ru.enzolu.invest.domain.port.PHOR_REPORTS
import ru.enzolu.invest.domain.port.POLYUS_FIGURES
import ru.enzolu.invest.domain.port.RUSHYDRO_2025
import ru.enzolu.invest.domain.port.RateRow
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.RateTable
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.YANDEX_RELEASES
import ru.enzolu.invest.domain.port.YandexFigures
import ru.enzolu.invest.domain.port.YandexRelease
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.marketdata.cbr.parseCbrXml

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

    private fun RestClient.bytes(url: String): ByteArray =
        get().uri(url).exchange { _, response ->
            require(response.statusCode.is2xxSuccessful)
            response.body.readNBytes(2_000_001).also { require(it.size <= 2_000_000) }
        }

    private fun RestClient.fetch(url: String, encoding: String = "UTF-8"): Document {
        val bytes = bytes(url)
        val html = charset(encoding).newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        return Jsoup.parse(html).apply {
            select("script,style,noscript,iframe,svg,form,[hidden],[aria-hidden=true]").remove()
            // Only the two PhosAgro indexes carry visible report links in Vue slots.
            select("template").filterNot { slot ->
                when (url) {
                    PHOR_REPORTS -> slot.hasAttr("v-slot:body")
                    ReportIssuer.PHOR.url -> slot.hasAttr("v-slot:content") || slot.hasAttr("v-slot:body")
                    else -> false
                }
            }.forEach { it.remove() }
        }
    }

    override fun interfaxIndex(): List<Headline> {
        val path = Regex("/business/([1-9][0-9]{0,9})")
        val links = rest.fetch(INTERFAX_BUSINESS).select(".timeline a[href]:has(h3)")
        require(links.isNotEmpty())
        return links.mapNotNull { link ->
            val id = path.matchEntire(link.attr("href"))?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
            val title = link.select("h3").singleOrNull()?.text()?.takeIf { it.length in 1..200 } ?: return@mapNotNull null
            val time = link.parent()?.select("time[datetime]")?.singleOrNull()?.attr("datetime") ?: return@mapNotNull null
            val date = runCatching { LocalDateTime.parse(time).atZone(MOSCOW).toInstant() }.getOrNull() ?: return@mapNotNull null
            Headline(id, title, date)
        }.distinct()
    }

    override fun interfaxArticle(id: Int): InterfaxArticle? {
        if (id <= 0) return null
        val url = INTERFAX_BUSINESS + id
        val doc = rest.fetch(url)
        if (doc.select("link[rel=canonical]").singleOrNull()?.attr("href") != url) return null
        val stamp = doc.select("meta[property=article:published_time]").singleOrNull()?.attr("content") ?: return null
        val published = runCatching { OffsetDateTime.parse(stamp).toInstant() }.getOrNull() ?: return null
        val article = doc.select("article[itemprop=articleBody]").singleOrNull() ?: return null
        val title = article.select("h1[itemprop=headline]").singleOrNull()?.text()?.takeIf { it.length in 1..200 } ?: return null
        val paragraphs = article.select("p").take(2).map { it.text() }
        if (paragraphs.firstOrNull().isNullOrBlank()) return null
        return InterfaxArticle(Headline(id, title, published), FetchedPage(url, paragraphs.joinToString("\n"), clock.instant()))
    }

    override fun issuerDividends(issuer: DividendIssuer): Map<LocalDate, Money> =
        dividendTable(issuer, rest.fetch(issuer.url))

    override fun polyusFigures() = polyusFigures(rest.fetch(POLYUS_FIGURES), clock.instant().moscowDate().year)

    override fun nornickelFigures() = nornickelFigures(rest.fetch(NORNICKEL_2025))

    override fun rusHydroFigures() = rusHydroFigures(rest.fetch(RUSHYDRO_2025))

    override fun magnitFigures(): List<MagnitYear> =
        magnitFigures(rest.fetch(MAGNIT_FIGURES), clock.instant().moscowDate().year)

    override fun yandexReleases(year: Int?): List<YandexRelease> {
        val today = clock.instant().moscowDate()
        if (year != null && year !in 2025..today.year) return emptyList()
        val url = if (year == null) YANDEX_RELEASES else "$YANDEX_RELEASES?year=$year"
        val reports = mutableListOf<YandexRelease>()
        for (item in rest.fetch(url).select("article.financials-list__item")) {
            val link = item.select("a.financials-list__title-link").singleOrNull() ?: return emptyList()
            val href = link.attr("href")
            val code = href.removePrefix("$YANDEX_RELEASES?year=").replace("&report=q", "Q")
            val release = YandexRelease.parse(code) ?: return emptyList()
            if (href != release.url || item.attr("data-url") != href || link.text() != "${release.quarter} квартал" ||
                (year != null && year != release.year)) return emptyList()
            val date = item.select(".financials-list__date .date").singleOrNull()?.text() ?: return emptyList()
            val published = runCatching { LocalDate.parse(date, longDate) }.getOrNull() ?: return emptyList()
            if (published <= release.date || release in reports) return emptyList()
            if (published <= today) reports += release
        }
        if (reports.map { it.year }.distinct().size != 1) return emptyList()
        return reports.sortedByDescending { it.date }
    }

    override fun yandexFigures(release: YandexRelease): YandexFigures? =
        if (release.date < clock.instant().moscowDate()) yandexFigures(rest.fetch(release.url), release) else null

    override fun latestAnnualReport(): AnnualReport? =
        latestPhorReport(rest.fetch(PHOR_REPORTS), clock.instant().moscowDate().year)

    override fun annualFigures(report: AnnualReport): List<AnnualFigures> =
        if (report.year < clock.instant().moscowDate().year) phorAnnualFigures(rest.fetch(report.url), report)
        else emptyList()

    override fun statements(issuer: ReportIssuer): List<ListedStatement> =
        statementIndex(issuer, rest.fetch(issuer.url), clock.instant().moscowDate())

    override fun calendarPosts(source: CalendarSource): List<CalendarPost> {
        val channel = source.channel
        val document = rest.fetch("https://t.me/s/$channel?q=${source.query}")
        val now = clock.instant()
        return document.select(".tgme_widget_message[data-post]").groupBy { it.attr("data-post") }
            .mapNotNull { (key, rows) ->
                val row = rows.singleOrNull() ?: return@mapNotNull null
                val id = key.substringAfter('/').toLongOrNull() ?: return@mapNotNull null
                if (id <= 0 || key != "$channel/$id" || row.select("[class*=tgme_widget_message_forwarded]").isNotEmpty())
                    return@mapNotNull null
                val owner = row.select("a.tgme_widget_message_owner_name").singleOrNull()
                if (owner?.attr("href") != "https://t.me/$channel") return@mapNotNull null
                val link = row.select("a.tgme_widget_message_date").singleOrNull() ?: return@mapNotNull null
                if (link.attr("href") != "https://t.me/$key") return@mapNotNull null
                val time = link.select("time[datetime]").singleOrNull()?.attr("datetime") ?: return@mapNotNull null
                val published = runCatching { OffsetDateTime.parse(time).toInstant() }.getOrNull() ?: return@mapNotNull null
                if (published > now) return@mapNotNull null
                val body = row.select(".tgme_widget_message_text").singleOrNull() ?: return@mapNotNull null
                body.select("i.emoji").remove()
                val text = body.text().takeIf { it.length in 1..1600 } ?: return@mapNotNull null
                CalendarPost(id, published, text)
            }
    }

    override fun keyDecision(): FetchedPage? {
        val document = rest.fetch(KEY_DECISION)
        val body = document.select("main#content .landing-text").singleOrNull()
        val paragraphs = (body ?: document).select("p").eachText()
        val lead = paragraphs.firstOrNull { it.startsWith("Совет директоров Банка России ") } ?: return null
        val end = lead.indexOf("годовых.")
        if (end < 0 || end + "годовых.".length > 300) return null
        val decision = lead.take(end + "годовых.".length)
        val notice = paragraphs.singleOrNull { it.startsWith("Следующее заседание Совета директоров Банка России") }
            ?.takeIf { body != null && it.length <= 300 && paragraphs.indexOf(it) > paragraphs.indexOf(lead) }
        return FetchedPage(KEY_DECISION, listOfNotNull(decision, notice).joinToString("\n"), clock.instant())
    }

    private fun keyRows(): List<Pair<LocalDate, String>> {
        val table = rest.fetch(KEY_TABLE).select("table.data")
            .singleOrNull { it.select("th").eachText() == listOf("Дата", "Ставка") } ?: return emptyList()
        val rows = table.select("tr").mapNotNull { row ->
            val cells = row.select("td")
            if (cells.isEmpty()) return@mapNotNull null
            if (cells.size != 2) return emptyList()
            LocalDate.parse(cells[0].text(), shortDate) to cells[1].text()
        }
        if (rows.zipWithNext().any { (a, b) -> a.first <= b.first }) return emptyList()
        return rows
    }

    override fun keyTable(): FetchedPage? {
        val (date, value) = keyRows().firstOrNull() ?: return null
        return FetchedPage(KEY_TABLE, "${shortDate.format(date)} $value", clock.instant())
    }

    override fun observations(window: MarketWindow): MarketValues? {
        if (window.till > clock.instant().moscowDate()) return null
        return try {
            when (window.series) {
                MarketSeries.KEY_RATE -> {
                    val (last, first) = keyRows().zipWithNext().singleOrNull { (b, a) ->
                        a.first == window.from && b.first == window.till
                    } ?: return null
                    MarketValues(positive(first.second), positive(last.second))
                }
                MarketSeries.USD -> cbrRates(window, "R01235")
                MarketSeries.EUR -> cbrRates(window, "R01239")
                MarketSeries.CNY -> cbrRates(window, "R01375")
                MarketSeries.IMOEX, MarketSeries.RGBI -> closes(window)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun positive(raw: String): BigDecimal {
        require(raw.matches(Regex("""[0-9]{1,9}([,.][0-9]{1,9})?""")))
        return raw.replace(',', '.').toBigDecimal().also { require(it.signum() > 0) }
    }

    private fun closes(window: MarketWindow): MarketValues {
        val history = IssTable.parse(moex.bytes(window.url).decodeToString(throwOnInvalidSequence = true)).getValue("history")
        val columns = listOf("SECID", "BOARDID", "TRADEDATE", "CLOSE")
        require(history.hasColumns(columns) && history.rows.size == 2)
        val values = history.rows.map { row ->
            require(row.size == columns.size && history.string(row, "SECID") == window.series.name &&
                history.string(row, "BOARDID") == "SNDX")
            history.date(row, "TRADEDATE") to positive(history.string(row, "CLOSE").orEmpty())
        }
        require(values.map { it.first } == listOf(window.from, window.till))
        return MarketValues(values.first().second, values.last().second)
    }

    private fun cbrRates(window: MarketWindow, id: String): MarketValues {
        val root = parseCbrXml(rest.bytes(window.url)).documentElement
        require(root.tagName == "ValCurs" && root.getAttribute("ID") == id)
        require(root.getAttribute("DateRange1") == shortDate.format(window.from) &&
            root.getAttribute("DateRange2") == shortDate.format(window.till))
        val rows = root.getElementsByTagName("Record")
        require(rows.length == 2)
        fun rate(index: Int, date: LocalDate): BigDecimal {
            val row = rows.item(index) as Element
            require(row.parentNode == root && row.getAttribute("Id") == id &&
                row.getAttribute("Date") == shortDate.format(date))
            fun field(tag: String): String {
                val nodes = row.getElementsByTagName(tag)
                require(nodes.length == 1 && nodes.item(0).parentNode == row)
                return nodes.item(0).textContent.trim()
            }
            require(field("Nominal") == "1")
            val value = positive(field("VunitRate"))
            require(value.compareTo(positive(field("Value"))) == 0)
            return value
        }
        return MarketValues(rate(0, window.from), rate(1, window.till))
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
