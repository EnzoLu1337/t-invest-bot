package ru.enzolu.invest

import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckSuggestion
import ru.enzolu.invest.digest.check.ReviewCheckBinding
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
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
        val requests = mutableListOf<CheckRequest>()
        val wired = WebReviewController(
            auth,
            provider(source),
            WebCheckExecutionSource { request -> requests += request; WebCheckResponse("ACCEPTED", "ok", false) },
            Clock.fixed(now, ZoneOffset.UTC),
            WebReviewAccountResolver { runId, ref, instrument -> if (runId == 7L && ref == "A1") binding("broker-1", instrument) else null },
        )

        wired.start(signedInitData(), ru.enzolu.invest.config.WebReviewRequest(accounts = listOf("A1"))).statusCode.value() shouldBe 202
        val presentation = wired.read(signedInitData(), 7).body as PortfolioReviewReport
        presentation.copy(checkOptions = emptyList()) shouldBe report
        val token = presentation.checkOptions.single().token
        wired.retry(signedInitData(), 7).statusCode.value() shouldBe 409
        val checked = wired.check(signedInitData(), 7, 0, token = token)
        wired.check(signedInitData(), 7, 0, token = token).statusCode.value() shouldBe 409

        checked.statusCode.value() shouldBe 200
        (checked.body as WebCheckResponse).submitted shouldBe false
        requests.single() shouldBe CheckRequest(
            ru.enzolu.invest.domain.policy.TradeSide.BUY, "SBER", 3, "123.45".toBigDecimal(),
            binding("broker-1", "I1").instrument, "broker-1", setOf(1L, 2L),
        )
    }

    @Test
    fun `archived alias without a live binding never checks a different account`() {
        val wired = WebReviewController(auth, provider(FakeReviewSource(report())),
            WebCheckExecutionSource { error("account resolution must fail closed") }, Clock.fixed(now, ZoneOffset.UTC))
        wired.check(signedInitData(), 7, 0).statusCode.value() shouldBe 409
    }

    @Test
    fun `ambiguous or malformed proposals do not default to a different quantity or price`() {
        val proposal = report().candidates.last()
        for (candidates in listOf(
            listOf(proposal, proposal),
            listOf(proposal.copy(attributes = mapOf("proposedLots" to "0"))),
            listOf(proposal.copy(attributes = mapOf("proposedLots" to "3", "checkPrice" to "-1"))),
        )) {
            val wired = WebReviewController(auth, provider(FakeReviewSource(report().copy(candidates = candidates))),
                WebCheckExecutionSource { error("invalid proposal") }, Clock.fixed(now, ZoneOffset.UTC),
                WebReviewAccountResolver { _, _, instrument -> binding("smaller", instrument) })
            (wired.read(signedInitData(), 7).body as PortfolioReviewReport).checkOptions.isEmpty() shouldBe true
            wired.check(signedInitData(), 7, 0).statusCode.value() shouldBe 409
        }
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

    @Test
    fun `check rejects altered target instrument and account membership before calculation`() {
        var current = binding("broker-1", "I1")
        val wired = WebReviewController(auth, provider(FakeReviewSource(report())),
            WebCheckExecutionSource { error("must not calculate") }, Clock.fixed(now, ZoneOffset.UTC),
            WebReviewAccountResolver { _, _, _ -> current })
        fun issue() = (wired.read(signedInitData(), 7).body as PortfolioReviewReport).checkOptions.single().token
        wired.check(signedInitData(), 7, 1, token = issue()).statusCode.value() shouldBe 409
        wired.check(signedInitData(), 7, 0, "incoming", issue()).statusCode.value() shouldBe 409
        val first = issue()
        current = current.copy(instrument = current.instrument.copy(uid = InstrumentUid("new")))
        wired.check(signedInitData(), 7, 0, token = first).statusCode.value() shouldBe 409
        val second = issue()
        current = current.copy(activeAccounts = setOf(1L))
        wired.check(signedInitData(), 7, 0, token = second).statusCode.value() shouldBe 409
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
        override fun canRetry(runId: Long) = report.runId == runId && report.blockedReason == "VALIDATION_FAILED"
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
    @Test
    fun `partial coverage and validation reason remain separate in the owner response`() {
        val blocked = report().copy(status = ReviewRunStatus.BLOCKED, coverage = ReviewCoverage.PARTIAL,
            decisions = emptyList(), blockedReason = "VALIDATION_FAILED",
            validationFailure = ru.enzolu.invest.domain.review.ValidationFailure("UNKNOWN_FACT", "review", 2))
        val wired = WebReviewController(auth, provider(FakeReviewSource(blocked)),
            WebCheckExecutionSource { error("no check") }, Clock.fixed(now, ZoneOffset.UTC))
        val view = wired.latest(signedInitData()).body as PortfolioReviewReport
        view.retryAvailable shouldBe true
        view.display.coverage shouldBe "Данные частичные"
        view.display.title shouldBe "Ревью остановлено"
        view.display.reason?.contains("решения, пункт 2") shouldBe true
        val body = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(view)
        body.contains("Ревью остановлено") shouldBe true
        body.contains("VALIDATION_FAILED") shouldBe true
        wired.retry(signedInitData(), view.runId).statusCode.value() shouldBe 202
    }
    private fun binding(account: String, ref: String) = ReviewCheckBinding(
        account,
        CheckSuggestion(InstrumentUid(ref), if (ref == "CAND_2") "LKOH" else "SBER", InstrumentType.SHARE, 1, CurrencyCode.RUB),
        setOf(1L, 2L),
    )

}
