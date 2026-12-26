package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebCalendarController
import ru.enzolu.invest.config.WebCalendarResponse
import ru.enzolu.invest.config.WebDividendController
import ru.enzolu.invest.config.WebCorporateCalendarSource
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebParityControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `calendar and dividends require auth and validate bounded views`() {
        val source = WebCorporateCalendarSource { page, from, through ->
            WebCalendarResponse("FRESH", now.toString(), warnings = listOf("${page.name}:${from}:${through}"))
        }
        val calendar = WebCalendarController(auth, source)
        val dividends = WebDividendController(auth, source)
        calendar.calendar(null, null, null).statusCode.value() shouldBe 401
        dividends.dividends(null, null, null, "summary").statusCode.value() shouldBe 401
        val signed = signedInitData()
        calendar.calendar(signed, "2026-12-21", "2026-12-20").statusCode.value() shouldBe 400
        dividends.dividends(signed, null, null, "unknown").statusCode.value() shouldBe 400
        for ((view, expected) in mapOf("summary" to CalendarPage.DIVIDENDS, "days" to CalendarPage.DIVIDENDS,
            "months" to CalendarPage.DIVIDENDS, "details" to CalendarPage.DIVIDEND_DETAILS,
            "history" to CalendarPage.DIVIDEND_HISTORY)) {
            val result = dividends.dividends(signed, null, null, view)
            result.statusCode.value() shouldBe 200
            (result.body as WebCalendarResponse).warnings.single() shouldBe "${expected.name}:null:null"
        }
        (dividends.dividends(signed, "2026-12-20", "2026-12-21", "details").body as WebCalendarResponse)
            .warnings.single() shouldBe "DIVIDEND_DETAILS:2026-12-20:2026-12-21"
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
