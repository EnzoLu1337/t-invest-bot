package ru.enzolu.invest.config

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.net.http.HttpClient
import java.nio.charset.Charset
import java.time.LocalDate
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import javax.net.ssl.SSLContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.marketdata.cbr.CbrClient

/**
 * Runs the production request factory against a local server: `MockRestServiceServer` replaces the factory, so
 * adapter tests cannot catch transport behaviour.
 */
class MarketDataHttpTest {

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `MOEX uses a dedicated TLS context without changing JVM defaults or enabling redirects`() {
        val defaultContext = SSLContext.getDefault()
        moexHttpClient().use { client ->
            client.sslContext() shouldNotBe defaultContext
            client.followRedirects() shouldBe HttpClient.Redirect.NEVER
        }
        SSLContext.getDefault() shouldBe defaultContext
    }

    @Test
    fun `CBR answer survives a server that sends raw deflate when asked for compression`() {
        // cbr.ru behind ddos-guard answers Accept-Encoding deflate with a raw deflate stream (no zlib header).
        val xml = """<?xml version="1.0" encoding="windows-1251"?><ValCurs Date="30.10.2026" name="Foreign Currency Market">""" +
            """<Valute ID="R01235"><NumCode>840</NumCode><CharCode>USD</CharCode><Nominal>1</Nominal><Name>Доллар США</Name><Value>80,5573</Value><VunitRate>80,5573</VunitRate></Valute>""" +
            """</ValCurs>"""
        val plain = xml.toByteArray(Charset.forName("windows-1251"))
        server.createContext("/scripts/XML_daily.asp") { exchange ->
            val acceptsDeflate = exchange.requestHeaders["Accept-Encoding"].orEmpty().any { "deflate" in it }
            val body = if (acceptsDeflate) rawDeflate(plain) else plain
            exchange.responseHeaders.add("Content-Type", "application/xml; charset=windows-1251")
            if (acceptsDeflate) exchange.responseHeaders.add("Content-Encoding", "deflate")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()

        val client = CbrClient(marketDataRestClientBuilder(), "http://127.0.0.1:${server.address.port}")

        client.fxRates(LocalDate.parse("2026-10-30")) shouldContainExactly listOf(
            OfficialFx(LocalDate.parse("2026-10-30"), CurrencyCode("USD"), BigDecimal("80.5573")),
        )
    }

    private fun rawDeflate(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DeflaterOutputStream(out, Deflater(Deflater.DEFAULT_COMPRESSION, true)).use { it.write(bytes) }
        return out.toByteArray()
    }
}
