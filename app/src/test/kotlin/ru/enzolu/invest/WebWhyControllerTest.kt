package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebWhyController
import ru.enzolu.invest.config.WebWhyOption
import ru.enzolu.invest.domain.port.IssueExcerpt
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.config.WebWhyResponse
import ru.enzolu.invest.config.WebWhySource
import ru.enzolu.invest.config.observationWebWhySource
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.port.DigestObservation
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebWhyControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val response = WebWhyResponse(
        state = "FRESH", number = 1, date = "2026-12-20", code = "SBER", instrumentRef = "uid:sber",
        action = "BUY", thesis = "Тезис", valuation = "Оценка", reason = "Причина", supportingFacts = emptyList(),
        counterArgument = "Риск", uncertainty = "Неопределённость", validUntil = "2027-01-20", policyBlocks = emptyList(),
        requestedLots = 1, maxBudgetRub = "1000", reviewKind = null, reviewReason = null,
    )

    @Test
    fun `web why requires Telegram authentication and validates number`() {
        val controller = WebWhyController(auth, WebWhySource { _, _ -> response })

        controller.why(null, "1", null).statusCode.value() shouldBe 401
        controller.why(signedInitData(), "0", null).statusCode.value() shouldBe 400
        controller.why(signedInitData(), "1", "bad-date").statusCode.value() shouldBe 400
    }

    @Test
    fun `web why returns saved explanation for a requested issue`() {
        val controller = WebWhyController(auth, WebWhySource { number, date ->
            if (number == 1 && date == LocalDate.of(2026, 12, 20)) response else null
        })

        val result = controller.why(signedInitData(), "1", "2026-12-20")

        result.statusCode.value() shouldBe 200
        result.body shouldBe response
    }

    @Test
    fun `observation source maps saved facts and explanation statements`() {
        val fact = Fact("f1", FactMetric.KEY_RATE, FactValue.Decimal("16.0".toBigDecimal(), FactUnit.PERCENT), FactSource.CBR, LocalDate.of(2026, 12, 19))
        val observation = DigestObservation(
            date = LocalDate.of(2026, 12, 20), code = "SBER", entry = WatchEntry(
                instrumentRef = "I1",
                reason = EvidenceStatement("Решение", listOf("f1")),
                counterArgument = EvidenceStatement("Риск", emptyList()),
                uncertainty = EvidenceStatement("Неопределённость", emptyList()),
            ), facts = listOf(fact), previousDate = null,
        )
        val source = observationWebWhySource(ObservationHistory { _, _ -> observation },
            LastIssue { IssueExcerpt(observation.date, "html", false) })
        source.latestDay() shouldBe observation.date

        val result = source.find(1, null)

        result?.supportingFacts?.single()?.value shouldBe "16.0"
        result?.reason shouldBe "Решение"
        result?.code shouldBe "SBER"
    }

    @Test
    fun `available explanations preserve sparse published numbers and require owner auth`() {
        var reads = 0
        val controller = WebWhyController(auth, WebWhySource { number, day ->
            reads++
            day shouldBe LocalDate.parse(response.date)
            response.copy(number = number).takeIf { number == 1 || number == 5 }
        })
        controller.available(null, null).statusCode.value() shouldBe 401
        controller.available("forged", response.date).statusCode.value() shouldBe 401
        controller.available(signedInitData(), "2026-02-29").statusCode.value() shouldBe 400
        controller.available(signedInitData(), null).body shouldBe emptyList<WebWhyOption>()
        reads shouldBe 0
        controller.available(signedInitData(), response.date).body shouldBe listOf(
            WebWhyOption(1, response.date, "WATCH", "SBER"),
            WebWhyOption(5, response.date, "RECOMMENDATION", "SBER"),
        )
        reads shouldBe 6
    }

    @Test
    fun `latest sent day is read once and an empty issue never borrows older explanations`() {
        val older = LocalDate.parse(response.date)
        val days = mutableListOf<LocalDate?>()
        var lookups = 0
        val source = object : WebWhySource {
            override fun latestDay() = older.plusDays((++lookups).toLong())
            override fun find(number: Int, date: LocalDate?): WebWhyResponse? {
                days += date
                return response.takeIf { date == older && number == 1 }
            }
        }
        val controller = WebWhyController(auth, source)
        controller.available(signedInitData(), null).body shouldBe emptyList<WebWhyOption>()
        days shouldBe List(6) { older.plusDays(1) }
        controller.available(signedInitData(), response.date).body shouldBe
            listOf(WebWhyOption(1, response.date, "WATCH", "SBER"))
        lookups shouldBe 1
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
