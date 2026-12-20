package ru.enzolu.invest.digest.evaluation

import java.time.Clock
import java.time.LocalDate
import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.analytics.evaluation.ShadowExecutionEvaluator
import ru.enzolu.invest.analytics.evaluation.ShadowOrderIntent
import ru.enzolu.invest.analytics.evaluation.EvaluationObservation
import ru.enzolu.invest.analytics.evaluation.EvaluationReport
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluation
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluationInput
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml

data class EvaluationSnapshot(
    val rows: List<RecommendationEvaluation>,
    val missingInstruments: Int,
    val missingBars: Int,
    val execution: ExecutionQualitySnapshot = ExecutionQualitySnapshot.EMPTY,
)

data class ExecutionQualitySnapshot(
    val orders: Int,
    val planned: Int,
    val filled: Int,
    val partial: Int,
    val rejected: Int,
    val unknown: Int,
    val averageFillRatio: BigDecimal?,
    val averageAdverseSlippage: BigDecimal?,
) {
    val receipts: Int get() = orders - planned

    companion object {
        val EMPTY = ExecutionQualitySnapshot(0, 0, 0, 0, 0, 0, null, null)
    }
}

/** Builds Stage 2 forecast-quality data from persisted official recommendations and local market history. */
class RecommendationEvaluationReport(
    private val history: RecommendationHistory,
    private val instruments: InstrumentRepository,
    private val bars: MarketBarRepository,
    private val clock: Clock,
    private val shadowOrders: ShadowOrderRepository? = null,
) {
    fun snapshot(from: LocalDate, through: LocalDate): EvaluationSnapshot {
        require(from <= through)
        var missingInstruments = 0
        var missingBars = 0
        val rows = history.issued(from, through).mapNotNull { (_, draft) ->
            val trade = draft.trade ?: return@mapNotNull null
            val instrument = instruments.findByUid(draft.uid)
            if (instrument == null) {
                missingInstruments++
                return@mapNotNull null
            }
            val horizon = trade.referenceAt.moscowDate().plusDays(draft.thesis.horizonDays.toLong())
            val asset = bars.findRange(draft.code, instrument.classCode, trade.referenceAt.moscowDate(), horizon)
            val benchmarkBoard = if (trade.bond) "SNDX" else "RTSI"
            val benchmark = bars.findRange(trade.benchmark, benchmarkBoard, trade.referenceAt.moscowDate(), horizon)
            val byDate = benchmark.associateBy { it.date }
            val observations = asset.mapNotNull { bar ->
                byDate[bar.date]?.let { index -> EvaluationObservation(bar.date, bar.close, index.close) }
            }
            if (observations.isEmpty()) missingBars++
            RecommendationEvaluator.evaluate(
                RecommendationEvaluationInput(draft.uid, draft.code, draft.action, trade.referenceAt,
                    draft.thesis.horizonDays, trade.referenceRub, trade.benchmarkValue), observations,
            )
        }
        val execution = shadowOrders?.find(from, through)?.let(::executionSnapshot) ?: ExecutionQualitySnapshot.EMPTY
        return EvaluationSnapshot(rows, missingInstruments, missingBars, execution)
    }

    fun report(from: LocalDate, through: LocalDate): Pair<EvaluationSnapshot, EvaluationReport> {
        val snapshot = snapshot(from, through)
        return snapshot to RecommendationEvaluator.report(snapshot.rows)
    }

    fun report(days: Long = 365): Pair<EvaluationSnapshot, EvaluationReport> {
        require(days > 0)
        val through = clock.instant().moscowDate()
        return report(through.minusDays(days - 1), through)
    }

    fun render(days: Long = 365): String {
        val (snapshot, report) = report(days)
        val through = clock.instant().moscowDate()
        val from = through.minusDays(days - 1)
        if (report.total == 0 && snapshot.missingInstruments == 0 && snapshot.execution.orders == 0) {
            return "<b>Качество рекомендаций</b>\nНет доставленных BUY/SELL рекомендаций за ${RuFormat.date(from)}–${RuFormat.date(through)}."
        }
        return buildString {
            append("<b>Качество рекомендаций</b>\n")
            append("Период · ${RuFormat.date(from)}–${RuFormat.date(through)}\n")
            append("Выпусков BUY/SELL · ${report.total}\n")
            append("Оценено · ${report.ready}\n")
            append("Ожидают горизонта · ${report.pending}\n")
            if (report.insufficientData > 0) append("Недостаточно данных · ${report.insufficientData}\n")
            if (snapshot.missingInstruments > 0) append("Нет identity инструмента · ${snapshot.missingInstruments}\n")
            if (snapshot.missingBars > 0) append("Нет согласованных баров · ${snapshot.missingBars}\n")
            report.forecastExcess?.let { append("Среднее превышение бенчмарка · ${formatPercent(it)}\n") }
            if (snapshot.execution.orders > 0) {
                val execution = snapshot.execution
                append("Shadow orders · ${execution.orders}, receipts · ${execution.receipts}\n")
                append("Исполнение · filled ${execution.filled}, partial ${execution.partial}, rejected ${execution.rejected}, unknown ${execution.unknown}\n")
                execution.averageFillRatio?.let { append("Средняя доля исполнения · ${formatPercent(it)}\n") }
                execution.averageAdverseSlippage?.let { append("Среднее adverse slippage · ${formatPercent(it)}\n") }
                if (execution.planned > 0) append("Ожидают receipt · ${execution.planned}\n")
            }
        }
    }

    private fun executionSnapshot(orders: List<ru.enzolu.invest.domain.port.ShadowOrder>): ExecutionQualitySnapshot {
        val planned = orders.count { it.status == ru.enzolu.invest.domain.port.ShadowOrderStatus.PLANNED }
        val qualities = orders.filter { it.status != ru.enzolu.invest.domain.port.ShadowOrderStatus.PLANNED }.map { order ->
            ShadowExecutionEvaluator.evaluate(
                ShadowOrderIntent(
                    idempotencyKey = order.idempotencyKey,
                    recommendationRunId = order.recommendationRunId,
                    accountId = order.accountId,
                    instrumentUid = order.instrumentUid,
                    side = order.side,
                    quantityLots = order.requestedLots,
                    quantityUnits = order.quantityUnits,
                    limitPriceRub = order.limitPrice,
                    bond = order.bond,
                    referencePriceRub = order.referencePrice,
                    issuedDate = order.issuedDate,
                ),
                SandboxOrderReceipt(
                    orderId = order.brokerOrderId ?: order.idempotencyKey,
                    requestedLots = order.requestedLots,
                    executedLots = order.executedLots,
                    status = order.status.name,
                    executedPrice = order.executedPrice,
                    receivedAt = order.receivedAt ?: order.createdAt,
                ),
            )
        }
        return ExecutionQualitySnapshot(
            orders = orders.size,
            planned = planned,
            filled = qualities.count { it.status == ru.enzolu.invest.analytics.evaluation.ShadowFillStatus.FILLED },
            partial = qualities.count { it.status == ru.enzolu.invest.analytics.evaluation.ShadowFillStatus.PARTIAL },
            rejected = qualities.count { it.status == ru.enzolu.invest.analytics.evaluation.ShadowFillStatus.REJECTED },
            unknown = qualities.count { it.status == ru.enzolu.invest.analytics.evaluation.ShadowFillStatus.UNKNOWN },
            averageFillRatio = qualities.average { it.fillRatio },
            averageAdverseSlippage = qualities.mapNotNull { it.adverseSlippage }.average(),
        )
    }

    private fun List<BigDecimal>.average(): BigDecimal? = if (isEmpty()) null
    else reduce(BigDecimal::add).divide(BigDecimal(size), SCALE, RoundingMode.HALF_EVEN)

    private fun <T> List<T>.average(selector: (T) -> BigDecimal): BigDecimal? =
        map(selector).average()

    private fun formatPercent(value: java.math.BigDecimal): String =
        escapeHtml(RuFormat.percentValue(value.multiply(java.math.BigDecimal("100"))))

    private companion object { const val SCALE = 12 }
}
