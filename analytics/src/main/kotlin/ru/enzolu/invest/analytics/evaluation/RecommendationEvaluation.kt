package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.time.moscowDate

/** One synchronized close for an instrument and its configured benchmark. */
data class EvaluationObservation(
    val date: LocalDate,
    val close: BigDecimal,
    val benchmark: BigDecimal,
) {
    init {
        require(close.signum() > 0 && benchmark.signum() > 0)
    }
}

data class RecommendationEvaluationInput(
    val uid: InstrumentUid,
    val code: String,
    val action: Advice,
    val issuedAt: Instant,
    val horizonDays: Int,
    val referencePrice: BigDecimal,
    val benchmarkAtIssue: BigDecimal,
    val triggeredAt: Instant? = null,
    val triggerPrice: BigDecimal? = null,
    val executedAt: Instant? = null,
    val executedPrice: BigDecimal? = null,
) {
    init {
        require(code.isNotBlank())
        require(action == Advice.BUY || action == Advice.SELL)
        require(horizonDays > 0)
        require(referencePrice.signum() > 0 && benchmarkAtIssue.signum() > 0)
        require(triggerPrice == null || triggerPrice.signum() > 0)
        require(executedPrice == null || executedPrice.signum() > 0)
        require(triggeredAt == null || triggeredAt >= issuedAt)
        require(executedAt == null || executedAt >= issuedAt)
        require(executedPrice == null || executedAt != null)
    }
}

enum class EvaluationStatus { READY, PENDING, INSUFFICIENT_DATA }

data class RelativeReturn(
    val asset: BigDecimal,
    val benchmark: BigDecimal,
    val excess: BigDecimal,
)

data class RecommendationEvaluation(
    val uid: InstrumentUid,
    val code: String,
    val status: EvaluationStatus,
    val horizonDate: LocalDate,
    val endpointDate: LocalDate? = null,
    val forecast: RelativeReturn? = null,
    val signal: RelativeReturn? = null,
    val triggerReached: Boolean = false,
)

data class EvaluationReport(
    val total: Int,
    val ready: Int,
    val pending: Int,
    val insufficientData: Int,
    val triggered: Int,
    val forecastExcess: BigDecimal?,
    val signalExcess: BigDecimal?,
    val signalSamples: Int,
) {
    init {
        require(total >= 0 && ready >= 0 && pending >= 0 && insufficientData >= 0 && triggered >= 0)
        require(ready + pending + insufficientData == total)
        require(triggered in 0..total)
        require(signalSamples in 0..total)
    }
}

/**
 * Evaluates one recommendation without inventing missing prices.
 * The first observation on or after the calendar horizon is the endpoint.
 */
object RecommendationEvaluator {
    fun evaluate(input: RecommendationEvaluationInput, observations: List<EvaluationObservation>): RecommendationEvaluation {
        val horizon = input.issuedAt.moscowDate().plusDays(input.horizonDays.toLong())
        val ordered = observations.sortedBy { it.date }
        val endpoint = ordered.firstOrNull { it.date >= horizon }
            ?: return RecommendationEvaluation(input.uid, input.code, EvaluationStatus.PENDING, horizon)
        if (endpoint.close.signum() <= 0 || endpoint.benchmark.signum() <= 0) {
            return RecommendationEvaluation(input.uid, input.code, EvaluationStatus.INSUFFICIENT_DATA, horizon, endpoint.date)
        }

        val direction = if (input.action == Advice.BUY) BigDecimal.ONE else BigDecimal.ONE.negate()
        val forecast = relative(input.referencePrice, input.benchmarkAtIssue, endpoint.close, endpoint.benchmark, direction)
        val signalBase = input.executedPrice ?: input.triggerPrice
        val signalAt = input.executedAt ?: input.triggeredAt
        val signalObservation = signalAt?.let { at -> ordered.firstOrNull { it.date >= at.moscowDate() } }
        val signal = if (signalBase != null && signalObservation != null) {
            relative(signalBase, signalObservation.benchmark, endpoint.close, endpoint.benchmark, direction)
        } else {
            null
        }
        return RecommendationEvaluation(input.uid, input.code, EvaluationStatus.READY, horizon, endpoint.date,
            forecast = forecast, signal = signal, triggerReached = input.triggeredAt != null)
    }

    fun report(results: List<RecommendationEvaluation>): EvaluationReport {
        val ready = results.filter { it.status == EvaluationStatus.READY }
        val pending = results.count { it.status == EvaluationStatus.PENDING }
        val insufficient = results.count { it.status == EvaluationStatus.INSUFFICIENT_DATA }
        fun average(values: List<BigDecimal>): BigDecimal? = values.takeIf { it.isNotEmpty() }
            ?.reduce(BigDecimal::add)?.divide(BigDecimal(values.size), SCALE, RoundingMode.HALF_EVEN)
        return EvaluationReport(
            total = results.size,
            ready = ready.size,
            pending = pending,
            insufficientData = insufficient,
            triggered = results.count { it.triggerReached },
            forecastExcess = average(ready.mapNotNull { it.forecast?.excess }),
            signalExcess = average(ready.mapNotNull { it.signal?.excess }),
            signalSamples = ready.count { it.signal != null },
        )
    }

    private fun relative(
        assetBase: BigDecimal,
        benchmarkBase: BigDecimal,
        assetEnd: BigDecimal,
        benchmarkEnd: BigDecimal,
        direction: BigDecimal,
    ): RelativeReturn {
        val asset = assetEnd.divide(assetBase, SCALE, RoundingMode.HALF_EVEN).subtract(BigDecimal.ONE).multiply(direction)
        val benchmark = benchmarkEnd.divide(benchmarkBase, SCALE, RoundingMode.HALF_EVEN).subtract(BigDecimal.ONE).multiply(direction)
        return RelativeReturn(asset, benchmark, asset.subtract(benchmark))
    }

    private const val SCALE = 12
}
