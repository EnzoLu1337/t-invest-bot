package ru.enzolu.invest.marketdata.cbr

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.string.shouldStartWith
import java.math.BigDecimal
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.Instant
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.content
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.MarketDataException

class CbrClientTest {
    private val base = "https://cbr.test"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val client = CbrClient(builder, base)

    @AfterEach
    fun verify() = server.verify()

    private fun date(text: String) = LocalDate.parse(text)

    private fun windows1251(xml: String) = withStatus(HttpStatus.OK)
        .contentType(MediaType.parseMediaType("application/xml; charset=windows-1251"))
        .body(xml.toByteArray(Charset.forName("windows-1251")))

    @Test
    fun `public events accept only original CBR links and valid past publications`() {
        val link = "https://www.cbr.ru/press/event/?id=33077"
        val date = "Tue, 15 Dec 2026 14:42:00 +0300"
        fun item(url: String, at: String = date) =
            "<item><title>Итоги &amp; обзор</title><link>$url</link><pubDate>$at</pubDate></item>"
        server.expect(requestTo("$base/rss/eventrss")).andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_XML).body("""
                <rss><channel>${item(link)}${item(link)}${item(link + "x")}${item(link.replace("www.cbr.ru", "www.cbr.ru.invalid"))}
                ${item(link + "1", "Tue, 15 Dec 2026 14:42:01 +0300")}${item(link + "2", "invalid")}</channel></rss>
            """.trimIndent().toByteArray()))
        val now = Instant.parse("2026-12-15T11:42:00Z")
        val feed = client.events(now)
        feed.partial shouldBe true
        feed.items.single().id shouldBe 33077
        feed.items.single().title shouldBe "Итоги & обзор"
        feed.items.single().publishedAt shouldBe now
    }

    @Test
    fun `daily rates are per unit, decoded from windows-1251 and dated by CBR`() {
        server.expect(requestTo("$base/scripts/XML_daily.asp?date_req=01/11/2026"))
            .andExpect(method(HttpMethod.GET))
            .andRespond(
                windows1251(
                    """<?xml version="1.0" encoding="windows-1251"?><ValCurs Date="31.10.2026" name="Foreign Currency Market">""" +
                        """<Valute ID="R01235"><NumCode>840</NumCode><CharCode>USD</CharCode><Nominal>1</Nominal><Name>Доллар США</Name><Value>80,5573</Value><VunitRate>80,5573</VunitRate></Valute>""" +
                        """<Valute ID="R01335"><NumCode>398</NumCode><CharCode>KZT</CharCode><Nominal>100</Nominal><Name>Тенге</Name><Value>17,6499</Value><VunitRate>0,176499</VunitRate></Valute>""" +
                        """<Valute ID="R01820"><NumCode>392</NumCode><CharCode>JPY</CharCode><Nominal>100</Nominal><Name>Иен</Name><Value>52,1234</Value></Valute>""" +
                        """</ValCurs>""",
                ),
            )

        client.fxRates(date("2026-11-01")) shouldContainExactly listOf(
            OfficialFx(date("2026-10-31"), CurrencyCode.USD, BigDecimal("80.5573")),
            OfficialFx(date("2026-10-31"), CurrencyCode("KZT"), BigDecimal("0.176499")),
            OfficialFx(date("2026-10-31"), CurrencyCode("JPY"), BigDecimal("0.521234")),
        )
    }

    private val keyRateRequest =
        """<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/">""" +
            """<soap:Body><KeyRateXML xmlns="http://web.cbr.ru/"><fromDate>2026-10-28</fromDate><ToDate>2026-10-30</ToDate>""" +
            """</KeyRateXML></soap:Body></soap:Envelope>"""

    @Test
    fun `key rates come from the SOAP service oldest first`() {
        server.expect(requestTo("$base/DailyInfoWebServ/DailyInfo.asmx"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header("SOAPAction", "\"http://web.cbr.ru/KeyRateXML\""))
            .andExpect(content().contentType("text/xml;charset=UTF-8"))
            .andExpect(content().string(keyRateRequest))
            .andRespond(
                withStatus(HttpStatus.OK).contentType(MediaType.parseMediaType("text/xml; charset=utf-8")).body(
                    """<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" """ +
                        """xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" xmlns:xsd="http://www.w3.org/2001/XMLSchema"><soap:Body>""" +
                        """<KeyRateXMLResponse xmlns="http://web.cbr.ru/"><KeyRateXMLResult><KeyRate xmlns="">""" +
                        """<KR><DT>2026-10-30T00:00:00+03:00</DT><Rate>14.00</Rate></KR>""" +
                        """<KR><DT>2026-10-29T00:00:00+03:00</DT><Rate>14.00</Rate></KR>""" +
                        """<KR><DT>2026-10-28T00:00:00+03:00</DT><Rate>16.50</Rate></KR>""" +
                        """</KeyRate></KeyRateXMLResult></KeyRateXMLResponse></soap:Body></soap:Envelope>""",
                ),
            )

        client.keyRates(date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            KeyRate(date("2026-10-28"), BigDecimal("16.5")),
            KeyRate(date("2026-10-29"), BigDecimal("14")),
            KeyRate(date("2026-10-30"), BigDecimal("14")),
        )
    }

    @Test
    fun `failures and DOCTYPE payloads become MarketDataException`() {
        server.expect(requestTo("$base/scripts/XML_daily.asp?date_req=30/10/2026"))
            .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE))
        server.expect(requestTo("$base/scripts/XML_daily.asp?date_req=29/10/2026")).andRespond(
            windows1251(
                """<?xml version="1.0" encoding="windows-1251"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>""" +
                    """<ValCurs Date="29.10.2026">&e;</ValCurs>""",
            ),
        )

        shouldThrow<MarketDataException> { client.fxRates(date("2026-10-30")) }.message shouldStartWith
            "CBR official rates on 2026-10-30 failed: "
        shouldThrow<MarketDataException> { client.fxRates(date("2026-10-29")) }.message shouldStartWith
            "CBR official rates on 2026-10-29 failed: "
    }

    @Test
    fun `key rate failures become MarketDataException`() {
        server.expect(requestTo("$base/DailyInfoWebServ/DailyInfo.asmx"))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR))

        val error = shouldThrow<MarketDataException> { client.keyRates(date("2026-10-28"), date("2026-10-30")) }
        error.message shouldStartWith "CBR key rate 2026-10-28..2026-10-30 failed: "
    }
}
