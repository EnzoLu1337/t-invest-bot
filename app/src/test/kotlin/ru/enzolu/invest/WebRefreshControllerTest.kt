package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebRefreshController
import ru.enzolu.invest.config.WebRefreshJob
import ru.enzolu.invest.config.WebRefreshKind
import ru.enzolu.invest.config.WebRefreshService
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebRefreshControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val auth = TelegramWebAppAuth("123:token", 42, clock)

    @Test
    fun `different refresh never follows an unrelated job or reuses its successful receipt`() {
        val gate = CountDownLatch(1)
        val worker = Executors.newSingleThreadExecutor()
        val service = WebRefreshService(clock, worker, mapOf(
            WebRefreshKind.PORTFOLIO to {
                check(gate.await(10, TimeUnit.SECONDS))
                ru.enzolu.invest.config.RefreshResult("done")
            },
            WebRefreshKind.MARKET to { error("must stay idle") },
        ))
        try {
            val controller = WebRefreshController(auth, service)
            controller.refresh(null, "portfolio").statusCode.value() shouldBe 401
            fun start(kind: String) = controller.refresh(signedInitData(), kind).body as WebRefreshJob
            start("calendar").state shouldBe "UNAVAILABLE"
            val first = start("portfolio")
            first.state shouldBe "QUEUED"
            start("portfolio").id shouldBe first.id
            start("market").state shouldBe "BUSY"
            gate.countDown()
            worker.submit {}.get(10, TimeUnit.SECONDS)
            start("market").id shouldBe "cooldown"
            val last = controller.status(signedInitData()).body as WebRefreshJob
            last.state shouldBe "SUCCESS"
            last.id shouldBe first.id
        } finally {
            gate.countDown()
            service.destroy()
        }
    }

    @Test
    fun `calendar distinguishes authorization failure from partial coverage and a completed empty scan`() {
        fun state(required: Int, good: Int, interrupted: Boolean = false) =
            ru.enzolu.invest.config.calendarRefreshResult(
                ru.enzolu.invest.digest.collect.CorporateRefreshSummary(required, good, interrupted),
            ).state
        state(2, 0) shouldBe "FAILED"
        state(2, 1) shouldBe "PARTIAL"
        state(2, 2) shouldBe "SUCCESS"
        state(0, 0) shouldBe "SUCCESS"
        state(0, 0, true) shouldBe "FAILED"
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
