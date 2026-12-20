package ru.enzolu.invest.llm

import com.sun.net.httpserver.HttpServer
import io.kotest.matchers.shouldBe
import java.net.InetSocketAddress
import java.net.URI
import java.nio.charset.StandardCharsets
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.port.ProviderBudget

class OmniRouteBudgetClientTest {
    private lateinit var server: HttpServer
    private var authorization = ""
    private var path = ""

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/usage/budget") { exchange ->
            path = exchange.requestURI.toString()
            authorization = exchange.requestHeaders.getFirst("Authorization")
            val body = """{"usedUsd":"8.5","limitUsd":"10","warningThreshold":"0.8","rejection":"budget exceeded"}"""
            exchange.sendResponseHeaders(200, body.toByteArray(StandardCharsets.UTF_8).size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    @Test
    fun `management read uses bounded endpoint and parses provider budget`() {
        val result = OmniRouteBudgetClient(
            URI("http://127.0.0.1:${server.address.port}/v1"), "key id", "management secret",
        ).read()

        result shouldBe ProviderBudget("8.5".toBigDecimal(), "10".toBigDecimal(), "0.8".toBigDecimal(), "budget exceeded")
        path shouldBe "/api/usage/budget?apiKeyId=key+id"
        authorization shouldBe "Bearer management secret"
    }

    @Test
    fun `management credentials and public endpoints are rejected`() {
        runCatching { OmniRouteBudgetClient(URI("https://provider.example/v1"), "", "secret") }
            .exceptionOrNull()?.message shouldBe "Provider management credentials are required"
        runCatching { OmniRouteBudgetClient(URI("http://provider.example/v1"), "id", "secret") }
            .exceptionOrNull()?.message shouldBe "OmniRoute management URL must use HTTPS"
    }
}
