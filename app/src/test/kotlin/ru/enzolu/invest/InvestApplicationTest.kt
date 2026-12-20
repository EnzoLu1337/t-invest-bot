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
import org.springframework.context.ApplicationContext
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.digest.collect.CorporateEventsSync
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.domain.port.CorporateEventsSource
import ru.enzolu.invest.schedule.CorporateEventsJob
import ru.enzolu.invest.schedule.DailyDigestJob
import ru.enzolu.invest.telegram.CommandRouter
import ru.enzolu.invest.telegram.CorporateCommand
import ru.enzolu.invest.telegram.TelegramPoller
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.config.WebAppController
import ru.enzolu.invest.config.WebShadowController
import ru.enzolu.invest.config.WebResearchController
import ru.enzolu.invest.schedule.SandboxAutomaticTradingJob

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.enabled=false",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
        "invest.digest.automatic-enabled=true",
        "invest.digest.omniroute.enabled=true",
        "invest.digest.omniroute.base-url=invalid uri",
        "invest.digest.omniroute.api-key=test-model-key",
        "invest.digest.omniroute.model=test-model",
    ],
)
@Import(PostgresTestcontainer::class)
class InvestApplicationTest(
    @Value("\${local.server.port}") private val port: Int,
    private val context: ApplicationContext,
) {

    @Test
    fun `telegram disabled omits all digest runtime beans even when flags are enabled`() {
        context.getBeanProvider(DigestRunner::class.java).ifAvailable shouldBe null
        context.getBeanProvider(DailyDigestJob::class.java).ifAvailable shouldBe null
        context.getBeanProvider(CommandRouter::class.java).ifAvailable shouldBe null
        context.getBeanProvider(TelegramPoller::class.java).ifAvailable shouldBe null
        context.getBeanProvider(DecisionPort::class.java).ifAvailable shouldBe null
    }

    @Test
    fun `ratings browser and schedule are absent unless opted in`() {
        context.getBeanProvider(ru.enzolu.invest.domain.port.IssueRatingSource::class.java).ifAvailable shouldBe null
        context.getBeanProvider(ru.enzolu.invest.schedule.IssueRatingJob::class.java).ifAvailable shouldBe null
    }

    @Test
    fun `sandbox trading channel is absent unless explicitly enabled`() {
        context.getBeanProvider(SandboxTradingPort::class.java).ifAvailable shouldBe null
        context.getBeanProvider(SandboxAutomaticTradingJob::class.java).ifAvailable shouldBe null
    }

    @Test
    fun `web app controller is absent unless explicitly enabled`() {
        context.getBeanProvider(WebAppController::class.java).ifAvailable shouldBe null
        context.getBeanProvider(WebResearchController::class.java).ifAvailable shouldBe null
        context.getBeanProvider(WebShadowController::class.java).ifAvailable shouldBe null
    }

    @Test
    fun `corporate event runtime beans are absent unless opted in`() {
        context.getBeanProvider(CorporateEventsSource::class.java).ifAvailable shouldBe null
        context.getBeanProvider(CorporateEventsSync::class.java).ifAvailable shouldBe null
        context.getBeanProvider(CorporateCalendar::class.java).ifAvailable shouldBe null
        context.getBeanProvider(CorporateEventsJob::class.java).ifAvailable shouldBe null
        context.getBeanProvider(CorporateCommand::class.java).ifAvailable shouldBe null
    }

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
