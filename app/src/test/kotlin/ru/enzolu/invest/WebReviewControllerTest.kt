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
import org.springframework.beans.factory.ObjectProvider
import ru.enzolu.invest.config.WebReviewController
import ru.enzolu.invest.config.WebReviewAccountResolver
import ru.enzolu.invest.config.WebUnavailableResponse
import ru.enzolu.invest.config.WebCheckExecutionSource
import ru.enzolu.invest.config.WebCheckResponse
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.digest.review.PortfolioReviewSource
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebReviewControllerTest {
    private val now = Instant.parse("2026-12-23T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val controller = WebReviewController(auth, absent(), WebCheckExecutionSource { error("not available") }, Clock.fixed(now, ZoneOffset.UTC))

    @Test
    fun `review report endpoint requires owner authentication`() {
        controller.read(null, 1).statusCode.value() shouldBe 401
        controller.read("bad", 1).statusCode.value() shouldBe 401
        controller.check(null, 1, 0).statusCode.value() shouldBe 401
    }

    @Test
    fun `review report endpoint validates id and exposes bounded unavailable response`() {
        controller.read(signedInitData(), 0).statusCode.value() shouldBe 400
        val response = controller.read(signedInitData(), 1)
        response.statusCode.value() shouldBe 200
        response.body shouldBe WebUnavailableResponse(message = "Ревью отключено")
        controller.check(signedInitData(), 1, 0).body shouldBe WebUnavailableResponse(message = "Ревью отключено")
    }

    @Test
    fun `review start rejects malformed account references as bad request`() {
        controller.start(
            signedInitData(),
            ru.enzolu.invest.config.WebReviewRequest(accounts = listOf("A 1")),
        ).statusCode.value() shouldBe 400
    }

    @Test
    fun `authenticated review route starts reads retries and checks without submission`() {
        val report = report()
        val source = FakeReviewSource(report)
        val requests = mutableListOf<ru.enzolu.invest.config.WebCheckRequest>()
        val wired = WebReviewController(
            auth,
            provider(source),
            WebCheckExecutionSource { request -> requests += request; WebCheckResponse("ACCEPTED", "ok", false) },
            Clock.fixed(now, ZoneOffset.UTC),
            WebReviewAccountResolver { ref -> if (ref == "A1") "broker-1" else null },
        )

        wired.start(signedInitData(), ru.enzolu.invest.config.WebReviewRequest(accounts = listOf("A1"))).statusCode.value() shouldBe 202
        wired.read(signedInitData(), 7).body shouldBe report
        wired.retry(signedInitData(), 7).body shouldBe report
        val checked = wired.check(signedInitData(), 7, 0)

        checked.statusCode.value() shouldBe 200
        (checked.body as WebCheckResponse).submitted shouldBe false
        requests.single() shouldBe ru.enzolu.invest.config.WebCheckRequest("BUY", "SBER", "3", "123.45", "broker-1")
    }

    private fun absent() = object : ObjectProvider<PortfolioReviewSource> {
        override fun getObject(vararg args: Any?): PortfolioReviewSource = error("not available")
        override fun getIfAvailable(): PortfolioReviewSource? = null
        override fun getIfAvailable(defaultSupplier: java.util.function.Supplier<PortfolioReviewSource>): PortfolioReviewSource = defaultSupplier.get()
        override fun getIfUnique(): PortfolioReviewSource? = null
        override fun getIfUnique(defaultSupplier: java.util.function.Supplier<PortfolioReviewSource>): PortfolioReviewSource = defaultSupplier.get()
        override fun iterator(): MutableIterator<PortfolioReviewSource> = mutableListOf<PortfolioReviewSource>().iterator()
        override fun stream(): java.util.stream.Stream<PortfolioReviewSource> = java.util.stream.Stream.empty()
        override fun orderedStream(): java.util.stream.Stream<PortfolioReviewSource> = java.util.stream.Stream.empty()
    }

    private fun provider(source: PortfolioReviewSource) = object : ObjectProvider<PortfolioReviewSource> {
        override fun getObject(vararg args: Any?): PortfolioReviewSource = source
        override fun getIfAvailable(): PortfolioReviewSource = source
        override fun getIfAvailable(defaultSupplier: java.util.function.Supplier<PortfolioReviewSource>): PortfolioReviewSource = source
        override fun getIfUnique(): PortfolioReviewSource = source
        override fun getIfUnique(defaultSupplier: java.util.function.Supplier<PortfolioReviewSource>): PortfolioReviewSource = source
        override fun iterator(): MutableIterator<PortfolioReviewSource> = mutableListOf(source).iterator()
        override fun stream(): java.util.stream.Stream<PortfolioReviewSource> = java.util.stream.Stream.of(source)
        override fun orderedStream(): java.util.stream.Stream<PortfolioReviewSource> = java.util.stream.Stream.of(source)
    }

    private class FakeReviewSource(private val report: PortfolioReviewReport) : PortfolioReviewSource {
        override fun latest() = report
        override fun read(runId: Long) = report.takeIf { it.runId == runId }
        override fun start(request: ru.enzolu.invest.domain.review.ReviewRequest) = report
        override fun retry(runId: Long) = report
    }

    private fun report() = PortfolioReviewReport(
        runId = 7,
        capturedAt = now,
        status = ReviewRunStatus.SUCCEEDED,
        coverage = ReviewCoverage.VERIFIED,
        evidence = listOf(ReviewEvidence("F1", ReviewEvidenceSource.PORTFOLIO, now.atZone(ZoneOffset.UTC).toLocalDate(), "A1", "I1", "MARKET_VALUE")),
        candidates = listOf(
            ReviewCandidate(
            "I1", "WRONG_ACCOUNT", "A2", true,
            listOf(ReviewEvidence("F1", ReviewEvidenceSource.PORTFOLIO, now.atZone(ZoneOffset.UTC).toLocalDate(), "A2", "I1", "MARKET_VALUE")),
            ReviewCoverage.VERIFIED,
        ),
        ReviewCandidate(
            "I1", "SBER", "A1", true,
            listOf(ReviewEvidence("F1", ReviewEvidenceSource.PORTFOLIO, now.atZone(ZoneOffset.UTC).toLocalDate(), "A1", "I1", "MARKET_VALUE")),
            ReviewCoverage.VERIFIED,
            attributes = mapOf("proposedLots" to "3", "checkPrice" to "123.45"),
        )),
        decisions = listOf(ReviewDecision(
            ReviewAction.BUY, "A1", "I1",
            reason = EvidenceStatement("Причина [F1]", listOf("F1")),
            counterArgument = EvidenceStatement("Риск [F1]", listOf("F1")),
            uncertainty = EvidenceStatement("Проверить [F1]", listOf("F1")),
        )),
    )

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
