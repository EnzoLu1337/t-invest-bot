package ru.enzolu.invest.llm

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import java.net.InetSocketAddress
import java.net.URI
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.RateExtraction

class KeyRateSearchTest {
    @Test
    fun `fixed search accepts exact CBR table only and reads structured extraction`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var requests = 0
        var results = """{"results":[{"url":"https://www.cbr.ru.fake/hd_base/KeyRate/"},{"url":"https://www.cbr.ru/hd_base/KeyRate/?x=42"}]}"""
        val quote = "Решение ЦБ"
        server.createContext("/v1/") { exchange ->
            val body = exchange.requestBody.readAllBytes().decodeToString()
            check(exchange.requestHeaders.getFirst("Authorization") == "Bearer test")
            requests++
            val reply = if (exchange.requestURI.path == "/v1/search") {
                check("site:cbr.ru" in body)
                results
            } else {
                check("json_schema" in body && quote in body)
                """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"{\"quote\":\"Решение ЦБ\",\"date\":\"2026-10-23\",\"rate\":\"14,00\"}"}}]}"""
            }.encodeToByteArray()
            exchange.sendResponseHeaders(200, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        server.start()
        try {
            val client = OmniRouteKeyRate(URI("http://127.0.0.1:${server.address.port}/v1"), "test", "model")
            client.findTable() shouldBe false
            results = """{"results":[{"url":"https://www.cbr.ru/hd_base/KeyRate/"}]}"""
            client.findTable() shouldBe true
            client.extract(quote) shouldBe RateExtraction(quote, "2026-10-23", "14,00")
            requests shouldBe 3
        } finally { server.stop(0) }
    }
}
