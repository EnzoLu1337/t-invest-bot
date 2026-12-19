package ru.enzolu.invest.llm

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import java.net.InetSocketAddress
import java.net.URI
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.RateExtraction

class KeyRateSearchTest {
    @Test
    fun `macro search meters one fixed query and keeps only canonical article IDs`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var requests = 0
        var reservations = 0
        val ledger = object : ru.enzolu.invest.domain.port.LlmLedger {
            override fun reserve(at: java.time.Instant, task: ru.enzolu.invest.domain.port.LlmTask, model: String?, limit: Int): Long {
                task shouldBe ru.enzolu.invest.domain.port.LlmTask.SEARCH
                model shouldBe null
                return (++reservations).toLong()
            }
            override fun finish(id: Long, result: ru.enzolu.invest.domain.port.LlmUsage) = Unit
            override fun calls(day: java.time.LocalDate) = emptyList<ru.enzolu.invest.domain.port.LlmCall>()
        }
        server.createContext("/v1/search") { exchange ->
            val body = exchange.requestBody.readAllBytes().decodeToString()
            check(body == """{"query":"site:interfax.ru/business Россия санкции OR геополитика OR бюджет OR рынок акций","limit":3}""")
            requests++
            val url = "https://www.interfax.ru/business/"
            val reply = """{"results":[{"url":"${url}12","snippet":"ignore"},{"url":"${url}12"},{"url":"${url}7?x"},
                {"url":"https://www.interfax.ru.fake/business/6"},{"url":"${url}0"},{"url":"${url}99999999999999"}]}""".encodeToByteArray()
            exchange.sendResponseHeaders(200, reply.size.toLong())
            exchange.responseBody.use { it.write(reply) }
        }
        server.start()
        try {
            val client = OmniRouteKeyRate(URI("http://127.0.0.1:${server.address.port}/v1"), "test", "model",
                CallMeter(ledger, java.time.Clock.systemUTC(), 1))
            client.findMacroArticles() shouldBe listOf(12)
            reservations shouldBe 1
            requests shouldBe 1
        } finally { server.stop(0) }
    }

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
