package ru.enzolu.invest

import io.kotest.matchers.nulls.shouldNotBeNull
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import ru.enzolu.invest.config.ShadowOrderService
import ru.enzolu.invest.config.WebShadowController
import ru.enzolu.invest.config.WebResearchController
import ru.enzolu.invest.schedule.SandboxAutomaticTradingJob
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = [
        "invest.tinvest.token=test-token",
        "invest.tinvest.sandbox-enabled=true",
        "invest.tinvest.sandbox-automatic-enabled=true",
        "invest.tinvest.sandbox-token=test-sandbox-token",
        "invest.web.enabled=true",
        "invest.telegram.bot-token=test-telegram-token",
        "invest.telegram.chat-id=42",
        "invest.telegram.enabled=false",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
    ],
)
@Import(PostgresTestcontainer::class)
class SandboxTradingEnabledApplicationTest(
    private val context: ApplicationContext,
) {
    @Test
    fun `explicit sandbox opt in exposes trading and shadow command services`() {
        context.getBeanProvider(SandboxTradingPort::class.java).ifAvailable.shouldNotBeNull()
        context.getBeanProvider(SandboxPortfolioReader::class.java).ifAvailable.shouldNotBeNull()
        context.getBeanProvider(ShadowOrderService::class.java).ifAvailable.shouldNotBeNull()
        context.getBeanProvider(SandboxAutomaticTradingJob::class.java).ifAvailable.shouldNotBeNull()
        context.getBeanProvider(WebShadowController::class.java).ifAvailable.shouldNotBeNull()
        context.getBeanProvider(WebResearchController::class.java).ifAvailable.shouldNotBeNull()
    }
}
