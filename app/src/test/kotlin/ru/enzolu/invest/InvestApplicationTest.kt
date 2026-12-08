package ru.enzolu.invest

import java.nio.file.Path
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.enabled=false",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
    ],
)
@Import(PostgresTestcontainer::class)
class InvestApplicationTest(@Value("\${local.server.port}") private val port: Int) {

    @Test
    fun `health endpoint reports UP with the database migrated`() {
        val response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI("http://localhost:$port/actuator/health")).GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )

        response.statusCode() shouldBe 200
        response.body() shouldContain "\"status\":\"UP\""
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun policyFiles(registry: DynamicPropertyRegistry) {
            val loader = Thread.currentThread().contextClassLoader
            registry.add("invest.policy.path") {
                Path.of(requireNotNull(loader.getResource("policy.yaml")).toURI()).toString()
            }
            registry.add("invest.policy.overrides-path") {
                Path.of(requireNotNull(loader.getResource("instrument-overrides.yaml")).toURI()).toString()
            }
        }
    }
}
