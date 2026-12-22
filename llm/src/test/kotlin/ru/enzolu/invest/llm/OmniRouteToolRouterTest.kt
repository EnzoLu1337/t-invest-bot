package ru.enzolu.invest.llm

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.net.InetSocketAddress
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.ToolRouteStatus
import ru.enzolu.invest.domain.port.Topic

class OmniRouteToolRouterTest {
    private val servers = mutableListOf<HttpServer>()

    @AfterEach
    fun stopServers() {
        servers.forEach { it.stop(0) }
    }

    @Test
    fun `router accepts only a strict read-only topic selection`() {
        val sample = DecisionJson.parseStrict("{\"status\":\"SELECTED\",\"topics\":[\"PORTFOLIO\",\"CANDIDATES\"]}")
        sample.jsonObject.keys shouldBe setOf("status", "topics")
        var request = ""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { servers += it }
        server.createContext("/v1/chat/completions") { exchange ->
            request = exchange.requestBody.readBytes().toString(UTF_8)
            val body = envelope("{\"status\":\"SELECTED\",\"topics\":[\"PORTFOLIO\",\"CANDIDATES\"]}")
            exchange.sendResponseHeaders(200, body.toByteArray(UTF_8).size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray(UTF_8)) }
        }
        server.start()

        val result = OmniRouteToolRouter(URI("http://127.0.0.1:${server.address.port}/v1"), "key", "model")
            .route("Как перераспределить структуру?", emptySet())

        request shouldContain "Как перераспределить структуру?"
        result.status shouldBe ToolRouteStatus.SELECTED
        result.topics shouldBe setOf(Topic.PORTFOLIO, Topic.CANDIDATES)
    }

    @Test
    fun `malformed or unsafe router output fails closed`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).also { servers += it }
        server.createContext("/v1/chat/completions") { exchange ->
            val body = envelope("{\"status\":\"SELECTED\",\"topics\":[\"WRITE\"]}")
            exchange.sendResponseHeaders(200, body.toByteArray(UTF_8).size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray(UTF_8)) }
        }
        server.start()

        val result = OmniRouteToolRouter(URI("http://127.0.0.1:${server.address.port}/v1"), "key", "model")
            .route("Что сделать?", emptySet())

        result.status shouldBe ToolRouteStatus.UNAVAILABLE
        result.topics shouldBe emptySet()
    }

    private fun envelope(content: String) = buildJsonObject {
        putJsonArray("choices") {
            add(buildJsonObject {
                put("finish_reason", "stop")
                putJsonObject("message") {
                    put("role", "assistant")
                    put("content", content)
                }
            })
        }
    }.toString()
}
