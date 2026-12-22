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
import ru.enzolu.invest.config.WebResearchActionController
import ru.enzolu.invest.config.WebResearchActionRequest
import ru.enzolu.invest.config.WebResearchActionResponse
import ru.enzolu.invest.config.WebResearchActionSource
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebResearchActionControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `research action requires auth and validates action`() {
        val controller = WebResearchActionController(auth, WebResearchActionSource { WebResearchActionResponse("FRESH", "ok") })

        controller.action(null, WebResearchActionRequest("macro", null)).statusCode.value() shouldBe 401
        controller.action(signedInitData(), WebResearchActionRequest("unknown", null)).statusCode.value() shouldBe 400
    }

    @Test
    fun `research action returns explicit structured result`() {
        val controller = WebResearchActionController(auth, WebResearchActionSource { request -> WebResearchActionResponse("FRESH", "${request.action}:${request.instrument}") })

        val response = controller.action(signedInitData(), WebResearchActionRequest("financials", "PHOR"))

        response.statusCode.value() shouldBe 200
        response.body shouldBe WebResearchActionResponse("FRESH", "financials:PHOR")
    }

    private fun signedInitData(): String {
        val values = linkedMapOf("auth_date" to now.epochSecond.toString(), "query_id" to "test", "user" to "{\"id\":42}")
        val check = values.toSortedMap().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        val secret = hmac("WebAppData", "123:token".toByteArray(StandardCharsets.UTF_8))
        val hash = hmacBytes(secret, check.toByteArray(StandardCharsets.UTF_8)).toHex()
        return values.entries.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}" } + "&hash=$hash"
    }

    private fun hmac(key: String, value: ByteArray) = hmacBytes(key.toByteArray(StandardCharsets.UTF_8), value)
    private fun hmacBytes(key: ByteArray, value: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm)); doFinal(value)
    }
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
