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
import ru.enzolu.invest.config.WebCheckController
import ru.enzolu.invest.config.WebCheckRequest
import ru.enzolu.invest.config.WebCheckResponse
import ru.enzolu.invest.config.WebCheckExecutionSource
import ru.enzolu.invest.config.WebCheckSuggestionsSource
import ru.enzolu.invest.config.WebCheckSuggestion
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebCheckControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val result = WebCheckResponse(
        state = "ACCEPTED", message = "План допустим", submitted = false, ticker = "SBER", side = "BUY",
        requestedLots = 1, allowedLots = 1, price = "100", amountRub = "1000", policyStatus = "DRAFT",
        constraints = emptyList(), notes = emptyList(), account = "A1",
    )

    @Test
    fun `web check requires authentication and validates request`() {
        val controller = WebCheckController(auth, WebCheckSuggestionsSource { emptyList() }, WebCheckExecutionSource { result })

        controller.check(null, WebCheckRequest("BUY", "SBER", "1", null)).statusCode.value() shouldBe 401
        controller.check(signedInitData(), WebCheckRequest("HOLD", "SBER", "1", null)).statusCode.value() shouldBe 400
        controller.check(signedInitData(), WebCheckRequest("BUY", "SBER", "0", null)).statusCode.value() shouldBe 400
        controller.check(signedInitData(), WebCheckRequest("BUY", "SBER", "1", null, "bad account!")).statusCode.value() shouldBe 400
    }

    @Test
    fun `web check returns explicit policy result and never submission`() {
        val controller = WebCheckController(
            auth,
            WebCheckSuggestionsSource { listOf(WebCheckSuggestion("SBER", "SHARE", 10, "RUB")) },
            WebCheckExecutionSource { request ->
                request.side.name shouldBe "BUY"
                request.ticker shouldBe "SBER"
                request.lots shouldBe 1
                request.price?.toPlainString() shouldBe "100"
                request.expected shouldBe null
                request.expectedAccounts shouldBe null
                result
            },
        )

        val suggestions = controller.suggestions(signedInitData())
        val checked = controller.check(signedInitData(), WebCheckRequest("BUY", "SBER", "1", "100"))

        suggestions.statusCode.value() shouldBe 200
        checked.body shouldBe result
        (checked.body as WebCheckResponse).submitted shouldBe false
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
