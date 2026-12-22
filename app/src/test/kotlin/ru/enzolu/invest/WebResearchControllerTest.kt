package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebResearchController
import ru.enzolu.invest.config.WebResearchItem
import ru.enzolu.invest.config.WebResearchResponse
import ru.enzolu.invest.config.WebResearchSource
import ru.enzolu.invest.config.createWebResearchSource
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebResearchControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val expected = WebResearchResponse(
        partial = false,
        items = listOf(WebResearchItem(7, "Публикация MOEX", "2026-12-20T11:00:00Z", "https://www.moex.com/n7")),
    )
    private val controller = WebResearchController(
        auth,
        WebResearchSource { expected },
    )

    @Test
    fun `research rejects requests without valid Telegram init data`() {
        controller.research(null, null).statusCode.value() shouldBe 401
    }

    @Test
    fun `research accepts bounded limit and returns sanitized headlines`() {
        val response = controller.research(signedInitData(), "20")

        response.statusCode.value() shouldBe 200
        response.body shouldBe expected
    }

    @Test
    fun `research rejects an invalid limit`() {
        controller.research(signedInitData(), "0").statusCode.value() shouldBe 400
        controller.research(signedInitData(), "51").statusCode.value() shouldBe 400
    }

    @Test
    fun `web research source exposes canonical MOEX URL`() {
        val source = NewsSource {
            NewsPage(listOf(Headline(7, "Публикация MOEX", now.minusSeconds(60))), partial = false)
        }

        val response = createWebResearchSource(source, Clock.fixed(now, ZoneOffset.UTC)).read(20)

        response.items.single().url shouldBe "https://www.moex.com/n7"
    }

    @Test
    fun `unsupported structured research section is explicit`() {
        val response = controller.research(signedInitData(), section = "fundamentals")

        response.statusCode.value() shouldBe 200
        (response.body as WebResearchResponse).state shouldBe "UNAVAILABLE"
        (response.body as WebResearchResponse).items shouldBe emptyList()
    }

    private fun signedInitData(): String {
        val values = linkedMapOf("auth_date" to now.epochSecond.toString(), "query_id" to "test", "user" to "{\"id\":42}")
        val check = values.toSortedMap().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        val secret = hmac("WebAppData", "123:token".toByteArray(StandardCharsets.UTF_8))
        val hash = hmacBytes(secret, check.toByteArray(StandardCharsets.UTF_8)).toHex()
        return values.entries.joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
        } + "&hash=$hash"
    }

    private fun hmac(key: String, value: ByteArray) = hmacBytes(key.toByteArray(StandardCharsets.UTF_8), value)

    private fun hmacBytes(key: ByteArray, value: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm))
        doFinal(value)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
