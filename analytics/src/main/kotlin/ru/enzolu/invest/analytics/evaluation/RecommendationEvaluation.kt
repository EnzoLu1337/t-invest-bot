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
    val runId: Long = 0,
    val assetClass: String = "UNKNOWN",
    val priceOnly: Boolean = false,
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
    val benchmark: BigDecimal?,
    val excess: BigDecimal?,
)

data class RecommendationEvaluation(
    val uid: InstrumentUid,
    val code: String,
    val runId: Long,
    val action: Advice,
    val assetClass: String,
    val status: EvaluationStatus,
    val horizonDate: LocalDate,
    val endpointDate: LocalDate? = null,
    val forecast: RelativeReturn? = null,
    val signal: RelativeReturn? = null,
    val triggerReached: Boolean = false,
    val hit: Boolean? = null,
    val maxDrawdown: BigDecimal? = null,
)

data class EvaluationSlice(
    val key: String,
    val total: Int,
    val ready: Int,
    val averageReturn: BigDecimal?,
    val averageExcess: BigDecimal?,
    val hitRate: BigDecimal?,
    val averageDrawdown: BigDecimal?,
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
    val forecastReturn: BigDecimal? = null,
    val benchmarkReturn: BigDecimal? = null,
    val hitRate: BigDecimal? = null,
    val hits: Int = 0,
    val hitSamples: Int = 0,
    val priceOnly: Int = 0,
    val averageDrawdown: BigDecimal? = null,
    val byAction: List<EvaluationSlice> = emptyList(),
    val byAssetClass: List<EvaluationSlice> = emptyList(),
) {
    init {
        require(total >= 0 && ready >= 0 && pending >= 0 && insufficientData >= 0 && triggered >= 0)
        require(ready + pending + insufficientData == total)
        require(triggered in 0..total)
        require(signalSamples in 0..total)
        require(hits in 0..hitSamples)
        require(hitSamples in 0..ready)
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
            ?: return RecommendationEvaluation(input.uid, input.code, input.runId, input.action, input.assetClass,
                EvaluationStatus.PENDING, horizon)
        if (endpoint.close.signum() <= 0 || endpoint.benchmark.signum() <= 0) {
            return RecommendationEvaluation(input.uid, input.code, input.runId, input.action, input.assetClass,
                EvaluationStatus.INSUFFICIENT_DATA, horizon, endpoint.date)
        }

        val direction = if (input.action == Advice.BUY) BigDecimal.ONE else BigDecimal.ONE.negate()
        val forecast = if (input.priceOnly) {
            val change = endpoint.close.divide(input.referencePrice, SCALE, RoundingMode.HALF_EVEN).subtract(BigDecimal.ONE)
            RelativeReturn(change.multiply(direction), null, null)
        } else relative(input.referencePrice, input.benchmarkAtIssue, endpoint.close, endpoint.benchmark, direction)
        val signalBase = input.executedPrice ?: input.triggerPrice
        val signalAt = input.executedAt ?: input.triggeredAt
        val signalObservation = signalAt?.let { at -> ordered.firstOrNull { it.date >= at.moscowDate() } }
        val signal = if (!input.priceOnly && signalBase != null && signalObservation != null) {
            relative(signalBase, signalObservation.benchmark, endpoint.close, endpoint.benchmark, direction)
        } else {
            null
        }
        val path = ordered.filter { it.date <= endpoint.date }.map { close ->
            if (input.action == Advice.BUY) close.close.divide(input.referencePrice, SCALE, RoundingMode.HALF_EVEN)
            else input.referencePrice.divide(close.close, SCALE, RoundingMode.HALF_EVEN)
        }
        var peak = BigDecimal.ONE
        var maxDrawdown = BigDecimal.ZERO
        path.forEach { value ->
            if (value > peak) peak = value
            val drawdown = value.divide(peak, SCALE, RoundingMode.HALF_EVEN).subtract(BigDecimal.ONE)
            if (drawdown < maxDrawdown) maxDrawdown = drawdown
        }
        return RecommendationEvaluation(input.uid, input.code, input.runId, input.action, input.assetClass,
            EvaluationStatus.READY, horizon, endpoint.date,
            forecast = forecast, signal = signal, triggerReached = input.triggeredAt != null)
            .copy(hit = (forecast.asset.signum() > 0).takeUnless { input.priceOnly },
                maxDrawdown = maxDrawdown.takeUnless { input.priceOnly })
    }

    fun report(results: List<RecommendationEvaluation>): EvaluationReport {
        val evaluated = results.filter { it.status == EvaluationStatus.READY }
        val ready = evaluated.filter { it.forecast?.benchmark != null }
        val pending = results.count { it.status == EvaluationStatus.PENDING }
        val insufficient = results.count { it.status == EvaluationStatus.INSUFFICIENT_DATA }
        fun average(values: List<BigDecimal>): BigDecimal? = values.takeIf { it.isNotEmpty() }
            ?.reduce(BigDecimal::add)?.divide(BigDecimal(values.size), SCALE, RoundingMode.HALF_EVEN)
        fun slice(key: String, values: List<RecommendationEvaluation>): EvaluationSlice {
            val completed = values.filter { it.status == EvaluationStatus.READY }
            val readyValues = completed.filter { it.forecast?.benchmark != null }
            val hits = readyValues.count { it.hit == true }
            val samples = readyValues.count { it.hit != null }
            return EvaluationSlice(key, values.size, completed.size,
                average(readyValues.mapNotNull { it.forecast?.asset }),
                average(readyValues.mapNotNull { it.forecast?.excess }),
                samples.takeIf { it > 0 }?.let { BigDecimal(hits).divide(BigDecimal(it), SCALE, RoundingMode.HALF_EVEN) },
                average(readyValues.mapNotNull { it.maxDrawdown }))
        }
        val hits = ready.count { it.hit == true }
        val hitSamples = ready.count { it.hit != null }
        return EvaluationReport(
            total = results.size,
            ready = evaluated.size,
            priceOnly = evaluated.size - ready.size,
            pending = pending,
            insufficientData = insufficient,
            triggered = results.count { it.triggerReached },
            forecastExcess = average(ready.mapNotNull { it.forecast?.excess }),
            signalExcess = average(ready.mapNotNull { it.signal?.excess }),
            signalSamples = ready.count { it.signal != null },
            forecastReturn = average(ready.mapNotNull { it.forecast?.asset }),
            benchmarkReturn = average(ready.mapNotNull { it.forecast?.benchmark }),
            hitRate = hitSamples.takeIf { it > 0 }?.let { BigDecimal(hits).divide(BigDecimal(it), SCALE, RoundingMode.HALF_EVEN) },
            hits = hits,
            hitSamples = hitSamples,
            averageDrawdown = average(ready.mapNotNull { it.maxDrawdown }),
            byAction = results.groupBy { it.action.name }.toSortedMap().map { (key, values) -> slice(key, values) },
            byAssetClass = results.groupBy { it.assetClass }.toSortedMap().map { (key, values) -> slice(key, values) },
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
