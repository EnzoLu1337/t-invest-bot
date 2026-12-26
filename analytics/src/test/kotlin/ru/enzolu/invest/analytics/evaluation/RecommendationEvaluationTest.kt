package ru.enzolu.invest.analytics.evaluation

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.instrument.InstrumentUid

class RecommendationEvaluationTest {
    private val issued = Instant.parse("2026-12-01T16:30:00Z")
    private val uid = InstrumentUid("share-1")

    private fun observation(date: String, close: String, benchmark: String) =
        EvaluationObservation(LocalDate.parse(date), BigDecimal(close), BigDecimal(benchmark))

    @Test
    fun `forecast uses first available close on or after calendar horizon`() {
        val result = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 2,
                BigDecimal("100"), BigDecimal("200")),
            listOf(observation("2026-12-02", "105", "202"), observation("2026-12-04", "110", "204")),
        )

        result.status shouldBe EvaluationStatus.READY
        result.endpointDate shouldBe LocalDate.parse("2026-12-04")
        result.forecast?.asset shouldBe BigDecimal("0.100000000000")
        result.forecast?.benchmark shouldBe BigDecimal("0.020000000000")
        result.forecast?.excess shouldBe BigDecimal("0.080000000000")
    }

    @Test
    fun `sell return is signed so falling asset beats rising benchmark`() {
        val result = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.SELL, issued, 1,
                BigDecimal("100"), BigDecimal("200")),
            listOf(observation("2026-12-02", "90", "202")),
        )

        result.forecast?.asset shouldBe BigDecimal("0.100000000000")
        result.forecast?.benchmark shouldBe BigDecimal("-0.010000000000")
        result.forecast?.excess shouldBe BigDecimal("0.110000000000")
    }

    @Test
    fun `selling an existing position does not create an inverse price portfolio`() {
        val result = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.SELL, issued, 2, 100.toBigDecimal(), 200.toBigDecimal()),
            listOf(observation("2026-12-02", "150", "201"), observation("2026-12-03", "95", "202")),
        )

        result.maxDrawdown.shouldBeNull()
        RecommendationEvaluator.report(listOf(result)).averageDrawdown.shouldBeNull()
    }

    @Test
    fun `an entry cannot borrow a later index close or follow the evaluation endpoint`() {
        val input = RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 2, 100.toBigDecimal(), 200.toBigDecimal(),
            executedAt = issued.plusSeconds(86400), executedPrice = 98.toBigDecimal())
        val closes = listOf(observation("2026-12-03", "110", "200"), observation("2026-12-04", "115", "202"))

        RecommendationEvaluator.evaluate(input, closes).signal.shouldBeNull()
        RecommendationEvaluator.evaluate(input.copy(executedAt = issued.plusSeconds(3 * 86400)), closes).signal.shouldBeNull()
    }

    @Test
    fun `a gain may trail the index while selling a rising laggard can beat it and ties never win`() {
        val input = RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 1, 100.toBigDecimal(), 200.toBigDecimal())
        val rising = listOf(observation("2026-12-02", "105", "220"))
        val buy = RecommendationEvaluator.evaluate(input, rising)
        val sale = RecommendationEvaluator.evaluate(input.copy(action = Advice.SELL), rising)
        val tie = RecommendationEvaluator.evaluate(input, listOf(observation("2026-12-02", "110", "220")))
        val bond = RecommendationEvaluator.evaluate(input.copy(priceOnly = true), rising)
        val pending = RecommendationEvaluator.evaluate(input, emptyList())
        val report = RecommendationEvaluator.report(listOf(buy, sale, tie, bond, pending))

        listOf(buy, sale, tie, bond, pending).map { it.hit } shouldBe listOf(true, false, true, null, null)
        listOf(buy, sale, tie, bond, pending).map { it.benchmarkHit } shouldBe listOf(false, true, false, null, null)
        report.hits shouldBe 2
        report.benchmarkHits shouldBe 1
        report.benchmarkSamples shouldBe 3
        report.benchmarkHitRate shouldBe BigDecimal("0.333333333333")
        report.byAction.single { it.key == "SELL" }.benchmarkHitRate shouldBe BigDecimal("1.000000000000")
        report.sandboxPriceSamples shouldBe 0
        report.sandboxPriceAdvantageRub.shouldBeNull()
        RecommendationEvaluator.report(listOf(bond, pending)).benchmarkHitRate.shouldBeNull()
    }

    @Test
    fun `drawdown starts at the issue and ignores earlier and later sessions`() {
        val input = RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 2, 100.toBigDecimal(), 200.toBigDecimal())
        val series = listOf(observation("2026-11-30", "1", "200"), observation("2026-12-01", "30", "200"),
            observation("2026-12-02", "90", "200"), observation("2026-12-03", "110", "200"),
            observation("2026-12-04", "1", "200"))

        RecommendationEvaluator.evaluate(input, series).maxDrawdown shouldBe BigDecimal("-0.100000000000")
    }

    @Test
    fun `missing horizon stays pending and does not become zero`() {
        val result = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 30,
                BigDecimal("100"), BigDecimal("200")),
            listOf(observation("2026-12-02", "105", "202")),
        )

        result.status shouldBe EvaluationStatus.PENDING
        result.forecast.shouldBeNull()
        result.signal.shouldBeNull()
    }

    @Test
    fun `trigger without fill reports signal from trigger price and marks trigger`() {
        val result = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 2,
                BigDecimal("100"), BigDecimal("200"),
                triggeredAt = Instant.parse("2026-12-02T16:00:00Z"), triggerPrice = BigDecimal("98")),
            listOf(observation("2026-12-02", "99", "201"), observation("2026-12-04", "110", "204")),
        )

        result.triggerReached shouldBe true
        result.signal?.asset shouldBe BigDecimal("0.122448979592")
        result.signal?.benchmark shouldBe BigDecimal("0.014925373134")
        result.signal?.excess shouldBe BigDecimal("0.107523606458")
    }

    @Test
    fun `report keeps pending and insufficient rows visible and averages only ready evidence`() {
        val ready = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 1,
                BigDecimal("100"), BigDecimal("200")),
            listOf(observation("2026-12-02", "110", "204")),
        )
        val pending = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(InstrumentUid("share-2"), "GAZP", Advice.BUY, issued, 30,
                BigDecimal("100"), BigDecimal("200")),
            listOf(observation("2026-12-02", "110", "204")),
        )
        val report = RecommendationEvaluator.report(listOf(ready, pending))

        report.total shouldBe 2
        report.ready shouldBe 1
        report.pending shouldBe 1
        report.insufficientData shouldBe 0
        report.triggered shouldBe 0
        report.forecastExcess shouldBe BigDecimal("0.080000000000")
        report.signalExcess shouldBe null
        report.signalSamples shouldBe 0
    }

    @Test
    fun `report exposes directional hit rate drawdown and action slices`() {
        val result = RecommendationEvaluator.evaluate(
            RecommendationEvaluationInput(uid, "SBER", Advice.BUY, issued, 3,
                BigDecimal("100"), BigDecimal("200"), assetClass = "SHARE"),
            listOf(observation("2026-12-02", "90", "200"), observation("2026-12-03", "110", "200"),
                observation("2026-12-04", "105", "200")),
        )

        result.hit shouldBe true
        result.maxDrawdown shouldBe BigDecimal("-0.100000000000")
        val report = RecommendationEvaluator.report(listOf(result))
        report.hitRate shouldBe BigDecimal("1.000000000000")
        report.averageDrawdown shouldBe BigDecimal("-0.100000000000")
        report.byAction.single().key shouldBe "BUY"
        report.byAssetClass.single().key shouldBe "SHARE"
    }
}
