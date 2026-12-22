package ru.enzolu.invest.config

import java.nio.file.Path
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class InvestPropertiesTest {

    @Test
    fun `toString never shows tokens`() {
        TinvestProperties(token = "t.SECRET").toString() shouldNotContain "SECRET"
        TelegramProperties(botToken = "123:SECRET", chatId = 42).toString().let {
            it shouldNotContain "SECRET"
            it shouldContain "chatId=42"
        }
        OmniRouteProperties(enabled = true, baseUrl = "https://router.example/v1", apiKey = "model-secret", model = "model-name")
            .toString().let {
                it shouldNotContain "model-secret"
                it shouldNotContain "router.example"
                it shouldNotContain "model-name"
            }
    }

    @Test
    fun `OmniRoute defaults use the configured Astra model`() {
        OmniRouteProperties().model shouldBe "cx/gpt-6.3-astra"
    }

    @Test
    fun `market defaults point at the public MOEX and CBR hosts`() {
        MarketProperties() shouldBe MarketProperties("https://iss.moex.com", "https://www.cbr.ru", syncOnStartup = true)
    }

    @Test
    fun `policy paths default to mounted read-only config files`() {
        PolicyProperties() shouldBe PolicyProperties(
            path = Path.of("/app/config/policy.yaml"),
            overridesPath = Path.of("/app/config/instrument-overrides.yaml"),
        )
    }

    @Test
    fun `web menu button requires an enabled HTTPS URL`() {
        WebAppProperties().menuButton() shouldBe null
        WebAppProperties(enabled = true, url = "http://localhost:8080/web/").menuButton() shouldBe null
        WebAppProperties(enabled = true, url = " https://invest.example/web/ ").menuButton()?.url shouldBe
            "https://invest.example/web/"
    }
}
