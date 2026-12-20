package ru.enzolu.invest

import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.telegram.CommandRouter

@SpringBootTest(
    properties = [
        "invest.tinvest.token=test-token",
        "invest.tinvest.target=127.0.0.1:9",
        "invest.tinvest.sandbox-enabled=true",
        "invest.tinvest.sandbox-token=test-sandbox-token",
        "invest.telegram.enabled=true",
        "invest.telegram.bot-token=123456:test-token",
        "invest.telegram.chat-id=1001",
        "invest.telegram.base-url=http://127.0.0.1:9",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
        "invest.digest.automatic-enabled=false",
        "invest.digest.omniroute.enabled=false",
    ],
)
@Import(PostgresTestcontainer::class, SandboxTelegramWiringTest.TestTelegramApi::class)
class SandboxTelegramWiringTest(
    @Autowired
    private val router: CommandRouter,
) {
    @Test
    fun `sandbox command is wired only for owner private route`() {
        router.message(1001, "/shadow status", false)!!.html shouldContain "Неизвестная команда"
        router.message(1001, "/shadow status", true)!!.html shouldContain "<b>Shadow</b>"
        router.handle("/help") shouldContain "/shadow"
    }

    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods = false)
    class TestTelegramApi {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        fun testTelegramApi(): ru.enzolu.invest.telegram.api.TelegramApi =
            DailyDigestIntegrationTest.IdleTelegramApi()
    }
}
