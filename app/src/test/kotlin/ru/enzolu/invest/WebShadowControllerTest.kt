package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebShadowController
import ru.enzolu.invest.config.WebShadowSource
import ru.enzolu.invest.config.WebShadowStatusResponse
import ru.enzolu.invest.config.WebShadowExecution
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebShadowControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val status = WebShadowStatusResponse(
        enabled = true,
        automaticEnabled = true,
        activeAccounts = 1,
        from = "2026-11-21",
        through = "2026-12-20",
        execution = WebShadowExecution(
            orders = 2, planned = 1, filled = 1, partial = 0, rejected = 0, unknown = 0,
            averageFillRatio = "1", averageAdverseSlippage = "0.01",
        ),
    )
    private val controller = WebShadowController(
        auth = auth,
        source = WebShadowSource { status },
        shadow = Optional.empty(),
    )

    @Test
    fun `shadow status rejects requests without valid Telegram init data`() {
        controller.status(null).statusCode.value() shouldBe 401
    }

    @Test
    fun `shadow status returns sanitized execution aggregates`() {
        val response = controller.status(signedInitData(42))

        response.statusCode.value() shouldBe 200
        response.body shouldBe status
    }

    @Test
    fun `shadow actions remain unavailable when sandbox is disabled`() {
        val response = controller.importAccounts(signedInitData(42))

        response.statusCode.value() shouldBe 409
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
