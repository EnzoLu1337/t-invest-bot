package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import ru.enzolu.invest.digest.check.CheckService
import java.nio.file.Path
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.context.annotation.Import
import ru.enzolu.invest.storage.PostgresTestcontainer
import ru.enzolu.invest.telegram.CommandRouter
import ru.enzolu.invest.telegram.TelegramPoller

/** Telegram beans are created when enabled; the poller targets a closed port and just backs off. */
@SpringBootTest(
    properties = [
        "invest.tinvest.token=test-token",
        "invest.telegram.bot-token=123456:test-token",
        "invest.telegram.chat-id=1001",
        "invest.telegram.base-url=http://127.0.0.1:9",
        "invest.market.sync-on-startup=false",
        "invest.schedule.collection-cron=-",
    ],
)
@Import(PostgresTestcontainer::class)
class TelegramWiringTest @Autowired constructor(private val context: ApplicationContext) {

    @Test
    fun `telegram poller is wired and started`() {
        context.getBean(TelegramPoller::class.java) shouldNotBe null
    }

    /** `/market` reads only stored data (empty here), so the routed command runs without any network call. */
    @Test
    fun `market command is routed to the stored market overview`() {
        context.getBean(CommandRouter::class.java).handle("/market") shouldStartWith "<b>Рынок</b>"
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

    @Test
    fun `check service is wired and invalid command does not sync broker`() {
        context.getBean(CheckService::class.java) shouldNotBe null
        context.getBean(CommandRouter::class.java).handle("/check") shouldBe
            "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }
}
