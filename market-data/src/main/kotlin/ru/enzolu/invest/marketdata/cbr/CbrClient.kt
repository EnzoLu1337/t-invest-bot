package ru.enzolu.invest.marketdata.cbr

import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.MathContext
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.MarketDataException

/**
 * Read-only Bank of Russia client (public data, no credentials). The [builder] must carry a request factory with
 * timeouts; every failure is a [MarketDataException].
 */
class CbrClient(builder: RestClient.Builder, baseUrl: String) : CbrPort, CbrEvents {

    private val rest = builder.baseUrl(baseUrl).build()

    override fun events(now: Instant): NewsPage = call("events") {
        val bytes = rest.get().uri("/rss/eventrss").exchange { _, response ->
            require(response.statusCode.is2xxSuccessful)
            response.body.readNBytes(1_000_001)
        }
        require(bytes.size <= 1_000_000)
        val root = parse(bytes).documentElement
        require(root.tagName == "rss")
        val rows = root.elements("channel").single().elements("item")
        val link = Regex("""https://www\.cbr\.ru/press/event/\?id=([1-9][0-9]{0,9})""")
        val parsed = rows.take(100).mapNotNull { item ->
            val id = link.matchEntire(item.childText("link").orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                ?: return@mapNotNull null
            val title = item.childText("title").orEmpty()
            if (title.length !in 1..300 || title.any { it.isISOControl() || it.category == CharCategory.FORMAT })
                return@mapNotNull null
            val published = try {
                OffsetDateTime.parse(item.childText("pubDate").orEmpty(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            } catch (_: java.time.format.DateTimeParseException) {
                return@mapNotNull null
            }
            if (published <= now) Headline(id, title, published) else null
        }
        val distinct = parsed.distinct()
        val unique = distinct.groupBy { it.id }.values.mapNotNull { it.singleOrNull() }
        NewsPage(unique.sortedByDescending { it.publishedAt }, parsed.size != rows.size || distinct.size != unique.size)
    }

    override fun fxRates(date: LocalDate): List<OfficialFx> = call("official rates on $date") {
        // The date goes into the template text: as a URI variable its slashes would be encoded as %2F.
        val bytes = rest.get().uri("/scripts/XML_daily.asp?date_req=${REQUEST_DATE.format(date)}")
            .retrieve().body(ByteArray::class.java) ?: throw MarketDataException("CBR returned an empty body")
        val root = parse(bytes).documentElement
        val ratesDate = LocalDate.parse(root.getAttribute("Date"), CBR_DATE)
        root.elements("Valute").map { valute ->
            val unitRate = valute.childText("VunitRate")?.let(::decimal)
                ?: decimal(valute.childText("Value")!!)
                    .divide(BigDecimal(valute.childText("Nominal")!!), MathContext.DECIMAL128)
            OfficialFx(ratesDate, CurrencyCode(valute.childText("CharCode")!!), unitRate.canonical())
        }
    }

    override fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> = call("key rate $from..$till") {
        val request = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">""" +
            """<soap:Body><KeyRateXML xmlns="http://web.cbr.ru/"><fromDate>$from</fromDate><ToDate>$till</ToDate>""" +
            """</KeyRateXML></soap:Body></soap:Envelope>"""
        val bytes = rest.post().uri("/DailyInfoWebServ/DailyInfo.asmx")
            .contentType(MediaType("text", "xml", StandardCharsets.UTF_8))
            .header("SOAPAction", "\"http://web.cbr.ru/KeyRateXML\"")
            .body(request)
            .retrieve().body(ByteArray::class.java) ?: throw MarketDataException("CBR returned an empty body")
        parse(bytes).documentElement.elements("KR")
            .map { kr ->
                val date = OffsetDateTime.parse(kr.childText("DT")!!).toLocalDate()
                KeyRate(date, BigDecimal(kr.childText("Rate")!!).canonical())
            }
            .sortedBy { it.date }
    }

    private fun parse(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        val builder = factory.newDocumentBuilder()
        // Without a handler the JDK parser prints every parse error to stderr before throwing.
        builder.setErrorHandler(StrictXmlErrors)
        return builder.parse(ByteArrayInputStream(bytes))
    }

    /** Rejects malformed XML, recoverable errors included; warnings are ignored. */
    private object StrictXmlErrors : ErrorHandler {
        override fun warning(exception: SAXParseException) {}

        override fun error(exception: SAXParseException) {
            throw exception
        }

        override fun fatalError(exception: SAXParseException) {
            throw exception
        }
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun Element.childText(tag: String): String? = elements(tag).firstOrNull()?.textContent?.trim()

    private fun decimal(text: String) = BigDecimal(text.replace(',', '.'))

    private fun <T> call(what: String, block: () -> T): T = try {
        block()
    } catch (e: Exception) {
        // DOM parsing throws checked SAXException and IOException, so catch Exception, not RuntimeException.
        throw MarketDataException("CBR $what failed: ${e.message}", e)
    }

    private companion object {
        val REQUEST_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        val CBR_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")
    }
}
