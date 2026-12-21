package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebMarketController
import ru.enzolu.invest.config.WebMarketResponse
import ru.enzolu.invest.config.WebMarketSource
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebMarketControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val expected = WebMarketResponse("STALE", now.toString(), listOf("stale"), emptyList(), null, emptyList(), null, emptyList(), null, null, emptyList())
    private val controller = WebMarketController(auth, WebMarketSource { expected })

    @Test
    fun `market rejects missing auth`() { controller.market(null).statusCode.value() shouldBe 401 }

    @Test
    fun `market returns stored response`() {
        val result = controller.market(signedInitData())
        result.statusCode.value() shouldBe 200
        result.body shouldBe expected
    }

    private fun signedInitData(): String {
        val values = linkedMapOf("auth_date" to now.epochSecond.toString(), "query_id" to "test", "user" to "{\"id\":42}")
        val check = values.toSortedMap().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        fun hmac(key: ByteArray, value: ByteArray): ByteArray = javax.crypto.Mac.getInstance("HmacSHA256").run { init(javax.crypto.spec.SecretKeySpec(key, algorithm)); doFinal(value) }
        val secret = hmac("WebAppData".toByteArray(), "123:token".toByteArray())
        val hash = hmac(secret, check.toByteArray()).joinToString("") { "%02x".format(it) }
        return values.entries.joinToString("&") { (key, value) -> "$key=${java.net.URLEncoder.encode(value, Charsets.UTF_8)}" } + "&hash=$hash"
    }
}
