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
    val requiresEntry: Boolean = false,
    val sandboxFill: SandboxPriceFill? = null,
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
    val noEntry: Boolean = false,
    /** Gross price difference against holding the original asset or cash. Excludes distributions and costs. */
    val sandboxPriceAdvantageRub: BigDecimal? = null,
) {
    val benchmarkHit: Boolean? get() = forecast?.excess?.let { it.signum() > 0 }
}

data class EvaluationSlice(
    val key: String,
    val total: Int,
    val ready: Int,
    val averageReturn: BigDecimal?,
    val averageExcess: BigDecimal?,
    val hitRate: BigDecimal?,
    val averageDrawdown: BigDecimal?,
    val benchmarkHitRate: BigDecimal? = null,
    val benchmarkSamples: Int = 0,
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
    val benchmarkHits: Int = 0,
    val benchmarkSamples: Int = 0,
    val benchmarkHitRate: BigDecimal? = null,
    val noEntry: Int = 0,
    val sandboxPriceSamples: Int = 0,
    val sandboxPriceAdvantageRub: BigDecimal? = null,
) {
    init {
        require(total >= 0 && ready >= 0 && pending >= 0 && insufficientData >= 0 && triggered >= 0)
        require(ready + pending + insufficientData == total)
        require(triggered in 0..total)
        require(signalSamples in 0..total)
        require(hits in 0..hitSamples)
        require(hitSamples in 0..ready)
        require(benchmarkHits in 0..benchmarkSamples && benchmarkSamples in 0..ready)
        require(noEntry in 0..ready && sandboxPriceSamples in 0..total)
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
        val direction = if (input.action == Advice.BUY) BigDecimal.ONE else BigDecimal.ONE.negate()
        val issued = input.issuedAt.moscowDate()
        val fill = input.sandboxFill?.takeIf { !input.priceOnly && it.date >= issued && it.date < endpoint.date }
        val row = RecommendationEvaluation(input.uid, input.code, input.runId, input.action, input.assetClass,
            EvaluationStatus.READY, horizon, endpoint.date, triggerReached = input.triggeredAt != null,
            sandboxPriceAdvantageRub = fill?.let { (endpoint.close - it.price) * it.units * direction })
        // Never pair an execution date with a trigger price or use a subsequent close as the entry index.
        val entry = when {
            fill != null -> fill.date to fill.price
            input.executedAt != null -> input.executedPrice?.let { input.executedAt.moscowDate() to it }
            input.triggeredAt != null -> input.triggerPrice?.let { input.triggeredAt.moscowDate() to it }
            else -> null
        }?.takeIf { !input.priceOnly && it.first < endpoint.date }
        val signal = entry?.let { (date, price) ->
            val index = ordered.singleOrNull { it.date == date }?.benchmark ?: return@let null
            relative(price, index, endpoint.close, endpoint.benchmark, direction)
        }
        val forecast = when {
            input.priceOnly -> {
                val change = endpoint.close.divide(input.referencePrice, SCALE, RoundingMode.HALF_EVEN).subtract(BigDecimal.ONE)
                RelativeReturn(change.multiply(direction), null, null)
            }
            !input.requiresEntry -> relative(input.referencePrice, input.benchmarkAtIssue, endpoint.close, endpoint.benchmark, direction)
            entry == null -> return row.copy(noEntry = true)
            signal == null -> return row.copy(status = EvaluationStatus.INSUFFICIENT_DATA)
            else -> signal
        }
        val drawdown = if (input.action == Advice.BUY && !input.priceOnly) {
            val (start, base) = if (input.requiresEntry) requireNotNull(entry) else issued to input.referencePrice
            maxDrawdown(base, ordered.filter { it.date > start && it.date <= endpoint.date })
        } else null
        return row.copy(forecast = forecast, signal = signal,
            hit = (forecast.asset.signum() > 0).takeUnless { input.priceOnly }, maxDrawdown = drawdown)
    }

    private fun maxDrawdown(base: BigDecimal, path: List<EvaluationObservation>): BigDecimal {
        var peak = base
        var worst = BigDecimal.ZERO
        path.forEach {
            peak = peak.max(it.close)
            worst = worst.min(it.close.divide(peak, SCALE, RoundingMode.HALF_EVEN) - BigDecimal.ONE)
        }
        return worst
    }

    fun report(results: List<RecommendationEvaluation>): EvaluationReport {
        val evaluated = results.filter { it.status == EvaluationStatus.READY }
        val ready = evaluated.filter { it.forecast?.benchmark != null }
        val pending = results.count { it.status == EvaluationStatus.PENDING }
        val insufficient = results.count { it.status == EvaluationStatus.INSUFFICIENT_DATA }
        fun average(values: List<BigDecimal>): BigDecimal? = values.takeIf { it.isNotEmpty() }
            ?.reduce(BigDecimal::add)?.divide(BigDecimal(values.size), SCALE, RoundingMode.HALF_EVEN)
        fun rate(hits: Int, samples: Int): BigDecimal? = samples.takeIf { it > 0 }
            ?.let { hits.toBigDecimal().divide(it.toBigDecimal(), SCALE, RoundingMode.HALF_EVEN) }
        fun slice(key: String, values: List<RecommendationEvaluation>): EvaluationSlice {
            val completed = values.filter { it.status == EvaluationStatus.READY }
            val readyValues = completed.filter { it.forecast?.benchmark != null }
            val hits = readyValues.count { it.hit == true }
            val samples = readyValues.count { it.hit != null }
            val comparison = readyValues.mapNotNull { it.benchmarkHit }
            return EvaluationSlice(key, values.size, completed.size,
                average(readyValues.mapNotNull { it.forecast?.asset }),
                average(readyValues.mapNotNull { it.forecast?.excess }),
                rate(hits, samples), average(readyValues.mapNotNull { it.maxDrawdown }),
                rate(comparison.count { it }, comparison.size), comparison.size)
        }
        val hits = ready.count { it.hit == true }
        val hitSamples = ready.count { it.hit != null }
        val comparison = ready.mapNotNull { it.benchmarkHit }
        val benchmarkHits = comparison.count { it }
        val advantages = results.mapNotNull { it.sandboxPriceAdvantageRub }
        return EvaluationReport(
            total = results.size,
            ready = evaluated.size,
            priceOnly = evaluated.count { it.forecast != null && it.forecast.benchmark == null },
            noEntry = evaluated.count { it.noEntry },
            pending = pending,
            insufficientData = insufficient,
            triggered = results.count { it.triggerReached },
            forecastExcess = average(ready.mapNotNull { it.forecast?.excess }),
            signalExcess = average(ready.mapNotNull { it.signal?.excess }),
            signalSamples = ready.count { it.signal != null },
            forecastReturn = average(ready.mapNotNull { it.forecast?.asset }),
            benchmarkReturn = average(ready.mapNotNull { it.forecast?.benchmark }),
            hitRate = rate(hits, hitSamples),
            hits = hits,
            hitSamples = hitSamples,
            benchmarkHits = benchmarkHits,
            benchmarkSamples = comparison.size,
            benchmarkHitRate = rate(benchmarkHits, comparison.size),
            sandboxPriceSamples = advantages.size,
            sandboxPriceAdvantageRub = advantages.reduceOrNull(BigDecimal::add),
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
