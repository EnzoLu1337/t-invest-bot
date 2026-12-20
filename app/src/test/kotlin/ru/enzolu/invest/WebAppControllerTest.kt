package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.nulls.shouldBeNull
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebAppController
import ru.enzolu.invest.config.WebPortfolioSource
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebAppControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val controller = WebAppController(
        TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC)),
        WebPortfolioSource { emptyList() },
    )

    @Test
    fun `web app rejects requests without valid Telegram init data`() {
        controller.portfolio(null).statusCode.value() shouldBe 401
        controller.portfolio("user=bad").statusCode.value() shouldBe 401
    }

    @Test
    fun `web app returns a sanitized stored portfolio contract`() {
        val response = controller.portfolio(signedInitData(42))
        response.statusCode.value() shouldBe 200
        response.body shouldBe ru.enzolu.invest.config.WebPortfolioResponse(emptyList())
    }

    private fun signedInitData(userId: Long): String {
        val values = linkedMapOf("auth_date" to now.epochSecond.toString(), "query_id" to "test", "user" to "{\"id\":$userId}")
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
