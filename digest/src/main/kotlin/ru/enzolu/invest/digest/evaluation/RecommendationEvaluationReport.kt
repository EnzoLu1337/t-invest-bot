package ru.enzolu.invest.digest.evaluation

import ru.enzolu.invest.analytics.evaluation.EvaluationStatus
import ru.enzolu.invest.analytics.evaluation.valueAt
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource
import ru.enzolu.invest.domain.port.RecommendationKey
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.port.ShadowOrder
import java.time.Clock
import java.time.LocalDate
import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.analytics.evaluation.ShadowExecutionEvaluator
import ru.enzolu.invest.analytics.evaluation.EvaluationObservation
import ru.enzolu.invest.analytics.evaluation.EvaluationReport
import ru.enzolu.invest.analytics.evaluation.EvaluationSlice
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluation
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluationInput
import ru.enzolu.invest.analytics.evaluation.RecommendationEvaluator
import ru.enzolu.invest.analytics.evaluation.SandboxPriceFill
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.IssuedRecommendation
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.digest.render.boundSingleLine
import ru.enzolu.invest.digest.render.expandFactText
import ru.enzolu.invest.digest.render.formatValue
import ru.enzolu.invest.digest.render.observationFactLabel
import ru.enzolu.invest.digest.render.sourceLabel
import ru.enzolu.invest.domain.digest.EvidenceStatement

data class RecommendationFactReport(
    val id: String,
    val metric: String,
    val value: String,
    val unit: String,
    val date: LocalDate,
    val source: String,
    val label: String = metric,
    val displayValue: String = value,
    val sourceLabel: String = source,
    val instrumentCode: String? = null,
)

data class RecommendationExecutionReport(
    val recommendationRunId: Long,
    val status: String,
    val requestedLots: Long,
    val executedLots: Long,
    val fillRatio: BigDecimal,
    val adverseSlippage: BigDecimal?,
    val referencePrice: BigDecimal,
    val executedPrice: BigDecimal?,
)

data class RecommendationVersionReport(
    val issuedDate: LocalDate,
    val runId: Long,
    val version: Int,
    val action: Advice,
    val thesis: String,
)

data class RecommendationReport(
    val issuedDate: LocalDate,
    val runId: Long,
    val version: Int,
    val previousRunId: Long?,
    val code: String,
    val action: Advice,
    val stance: Stance,
    val thesis: String,
    val valuation: String?,
    val supportingFacts: List<RecommendationFactReport>,
    val sourceFactIds: List<String>,
    val counterArgument: String,
    val uncertainty: String,
    val horizonDays: Int,
    val validUntil: LocalDate,
    val entryConditions: List<String>,
    val cancellationConditions: List<String>,
    val requestedLots: Long?,
    val positionLots: Long?,
    val lotSize: Int?,
    val amountRub: BigDecimal?,
    val maxBudgetRub: BigDecimal?,
    val policyBlocks: List<String>,
    val policyConstraints: List<String>,
    val policyDraft: Boolean?,
    val currentStatus: String,
    val sandboxExecutions: List<RecommendationExecutionReport>,
    val forecastReturn: BigDecimal? = null,
    val benchmarkReturn: BigDecimal? = null,
    val forecastExcess: BigDecimal? = null,
    val hit: Boolean? = null,
    val maxDrawdown: BigDecimal? = null,
    val evaluationStatus: String? = null,
    val priceOnly: Boolean = false,
    val officialOrdinal: Int? = null,
    val contextFacts: List<RecommendationFactReport> = emptyList(),
    val comparisonFacts: List<RecommendationFactReport> = emptyList(),
    val history: List<RecommendationVersionReport> = emptyList(),
    val benchmarkHit: Boolean? = null,
    val noEntry: Boolean = false,
    val sandboxPriceAdvantageRub: BigDecimal? = null,
    val unverifiedUnits: Boolean = false,
)

data class EvaluationSnapshot(
    val rows: List<RecommendationEvaluation>,
    val missingInstruments: Int,
    val missingBars: Int,
    val execution: ExecutionQualitySnapshot = ExecutionQualitySnapshot.EMPTY,
    val recommendations: List<RecommendationReport> = emptyList(),
    val unverifiedUnits: Int = 0,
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

private val IssuedRecommendation.key get() = RecommendationKey(runId, draft.uid)

private fun ShadowOrder.asOf(through: LocalDate): ShadowOrder? = when {
    createdAt.moscowDate() > through -> null
    receivedAt?.moscowDate()?.let { it > through } == true -> copy(
        status = ShadowOrderStatus.PLANNED, brokerOrderId = null, executedLots = 0, executedPrice = null, receivedAt = null, executedCurrency = null,
    )
    else -> this
}

/** Builds recommendation-quality data from published runs and local market history. */
class RecommendationEvaluationReport(
    private val history: RecommendationHistory,
    private val instruments: InstrumentRepository,
    private val bars: MarketBarRepository,
    private val clock: Clock,
    private val shadowOrders: ShadowOrderRepository? = null,
    private val observations: ObservationHistory? = null,
    private val instrumentActions: InstrumentActionsSource = InstrumentActionsSource { null },
) {
    fun snapshot(from: LocalDate, through: LocalDate): EvaluationSnapshot {
        require(from <= through)
        var missingInstruments = 0
        var missingBars = 0
        val issued = history.issuedDetailed(from, through)
        val orders = shadowOrders?.find(from, through).orEmpty().mapNotNull { it.asOf(through) }
        val byRecommendation = orders.groupBy { RecommendationKey(it.recommendationRunId, it.instrumentUid) }
        val unverifiedUnits = mutableSetOf<RecommendationKey>()
        val actions by lazy(LazyThreadSafetyMode.NONE) {
            try {
                instrumentActions.load()
            } catch (interrupted: InterruptedException) {
                throw interrupted
            } catch (_: Exception) {
                null
            }
        }
        val evaluated = issued.mapNotNull { item ->
            val draft = item.draft
            val trade = draft.trade ?: return@mapNotNull null
            val horizon = trade.referenceAt.moscowDate().plusDays(draft.thesis.horizonDays.toLong())
            val instrument = instruments.findByUid(draft.uid)
            if (instrument == null) {
                missingInstruments++
                return@mapNotNull item to RecommendationEvaluation(draft.uid, draft.code, item.runId, draft.action,
                    "UNKNOWN", EvaluationStatus.INSUFFICIENT_DATA, horizon, triggerReached = item.triggered)
            }
            val start = trade.referenceAt.moscowDate()
            val asset = bars.findRange(draft.code, instrument.classCode, start, through)
            val benchmarkBoard = if (trade.bond) "SNDX" else "RTSI"
            val benchmark = bars.findRange(trade.benchmark, benchmarkBoard, start, through)
            val byDate = benchmark.associateBy { it.date }
            val common = asset.sortedBy { it.date }.filter { it.date in start..through && it.date in byDate }
            val endpoint = common.firstOrNull { it.date >= horizon }
            // The issue, fill and close must all use the same units. Retain the card and the
            // original receipt, but never compare unadjusted prices across a split.
            if (endpoint != null && !trade.bond) {
                val splits = actions?.splits(draft.uid)
                if (splits == null || splits.between(start, endpoint.date) != null) {
                    unverifiedUnits += item.key
                    return@mapNotNull item to RecommendationEvaluation(draft.uid, draft.code, item.runId, draft.action,
                        instrument.type.evaluationClass(), EvaluationStatus.INSUFFICIENT_DATA, horizon,
                        endpointDate = endpoint.date, triggerReached = item.triggered)
                }
            }
            val due = MarketCalendar.nextTradingDay(horizon.minusDays(1)) <= through
            val window = common.takeWhile { endpoint == null || it.date <= endpoint.date }
            val verifiedQuote = trade.bondQuote?.takeIf {
                it.matches(draft.uid, draft.code, start, trade.referenceRub) && it.board == instrument.classCode
            }
            val identityValid = instrument.uid == draft.uid && instrument.ticker == draft.code &&
                instrument.currency == CurrencyCode.RUB && trade.bond == (instrument.type == InstrumentType.BOND) &&
                trade.benchmark == (if (trade.bond) "RGBITR" else "MCFTR")
            val observations = window.mapNotNull observation@{ bar ->
                val index = byDate.getValue(bar.date)
                if (!identityValid || bar.secid != draft.code || bar.board != instrument.classCode ||
                    index.secid != trade.benchmark || index.board != benchmarkBoard ||
                    index.unit != QuoteUnit.POINTS) return@observation null
                val close = if (trade.bond) verifiedQuote?.valueAt(bar)
                    else bar.close.takeIf { bar.unit == QuoteUnit.CURRENCY }
                EvaluationObservation(bar.date, close ?: return@observation null, index.close)
            }
            val insufficient = (endpoint == null && due) || (endpoint != null && observations.size != window.size)
            val conditional = trade.levels?.min != null || trade.onEvent != null
            val fill = SandboxPriceFill.verified(item, instrument, byRecommendation[item.key].orEmpty())
            val result = if (insufficient) RecommendationEvaluation(draft.uid, draft.code, item.runId, draft.action,
                instrument.type.evaluationClass(), EvaluationStatus.INSUFFICIENT_DATA, horizon)
            else RecommendationEvaluator.evaluate(
                RecommendationEvaluationInput(draft.uid, draft.code, draft.action, trade.referenceAt,
                    draft.thesis.horizonDays, trade.referenceRub, trade.benchmarkValue,
                    runId = item.runId, assetClass = instrument.type.evaluationClass(), priceOnly = trade.bond,
                    requiresEntry = conditional, sandboxFill = fill), observations,
            )
            if (result.status == EvaluationStatus.INSUFFICIENT_DATA) missingBars++
            item to result.copy(triggerReached = item.triggered)
        }
        val rows = evaluated.map { it.second }
        val execution = orders.takeIf { shadowOrders != null }?.let(::executionSnapshot) ?: ExecutionQualitySnapshot.EMPTY
        val results = evaluated.associate { it.first.key to it.second }
        val historyByUid = issued.groupBy { it.draft.uid }
        val recommendations = issued.map { item ->
            recommendationReport(item, through, byRecommendation[item.key].orEmpty(), results[item.key],
                historyByUid[item.draft.uid].orEmpty(), item.key in unverifiedUnits)
        }
        return EvaluationSnapshot(rows, missingInstruments, missingBars, execution, recommendations, unverifiedUnits.size)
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
        if (report.total == 0 && snapshot.missingInstruments == 0 && snapshot.execution.orders == 0 &&
            snapshot.recommendations.isEmpty()
        ) {
            return "<b>Качество рекомендаций</b>\nНет доставленных BUY/SELL рекомендаций за ${RuFormat.date(from)}–${RuFormat.date(through)}."
        }
        return buildString {
            append("<b>Качество рекомендаций</b>\n")
            append("Период · ${RuFormat.date(from)}–${RuFormat.date(through)}\n")
            val watches = snapshot.recommendations.count { it.currentStatus == "OBSERVATION" }
            if (watches > 0) {
                appendLine("Наблюдения из ревью · $watches. Бот не выставляет по ним заявки и не учитывает их в доходности.")
                if (watches == snapshot.recommendations.size && snapshot.execution.orders == 0) {
                    appendLine("За период нет рекомендаций BUY/SELL для оценки.")
                    renderRecommendations(snapshot.recommendations)
                    return@buildString
                }
            }
            append("Выпусков BUY/SELL · ${report.total}\n")
            append("Есть цены на горизонте · ${report.ready}\n")
            append("Ожидают горизонта · ${report.pending}\n")
            if (report.insufficientData > 0) append("Недостаточно данных · ${report.insufficientData}\n")
            if (snapshot.missingInstruments > 0) append("Инструмент не найден · ${snapshot.missingInstruments}\n")
            if (snapshot.missingBars > 0) append("Нет согласованных баров · ${snapshot.missingBars}\n")
            if (snapshot.unverifiedUnits > 0) appendLine("Дробление или непроверенная история дроблений · ${snapshot.unverifiedUnits}")
            if (report.priceOnly > 0) append("Только изменение цены с НКД, вне средних · ${report.priceOnly}\n")
            if (report.noEntry > 0) {
                appendLine("Недостаточно данных об исполнении в песочнице · ${report.noEntry}. Эти идеи не входят в статистику точности.")
            }
            report.hitRate?.let { appendLine("Угадано направление цены · ${formatPercent(it)} (${report.hits}/${report.hitSamples})") }
            report.benchmarkHitRate?.let {
                appendLine("Лучше индекса по направлению · ${formatPercent(it)} (${report.benchmarkHits}/${report.benchmarkSamples})")
                appendLine("Для BUY изменение цены должно быть выше изменения индекса, для SELL — ниже. Равенство не засчитывается.")
                appendLine("Отсчёт от цены выпуска, для условных идей — от исполнения в песочнице и закрытия индекса в тот же день.")
                appendLine("Для SELL знак изменений обратный. Сравниваем цену без выплат с индексом полной доходности MCFTR.")
            }
            report.forecastReturn?.let { appendLine("Среднее изменение цены по направлению · ${formatPercent(it)}") }
            report.benchmarkReturn?.let { appendLine("Среднее изменение индекса по направлению · ${formatPercent(it)}") }
            report.forecastExcess?.let { appendLine("Средняя разница с индексом · ${formatPoints(it)}") }
            report.averageDrawdown?.let { append("Средняя просадка BUY · ${formatPercent(it)}\n") }
            renderSlices("Срез по действиям", report.byAction)
            renderSlices("Срез по классам", report.byAssetClass)
            if (snapshot.execution.orders > 0) {
                val execution = snapshot.execution
                append("Shadow orders · ${execution.orders}, receipts · ${execution.receipts}\n")
                append("Исполнение · filled ${execution.filled}, partial ${execution.partial}, rejected ${execution.rejected}, unknown ${execution.unknown}\n")
                execution.averageFillRatio?.let { append("Средняя доля исполнения · ${formatPercent(it)}\n") }
                execution.averageAdverseSlippage?.let { append("Среднее adverse slippage · ${formatPercent(it)}\n") }
                if (execution.planned > 0) append("Ожидают receipt · ${execution.planned}\n")
                report.sandboxPriceAdvantageRub?.let {
                    appendLine("Песочница · разница по цене относительно бездействия на исполненный объём " +
                        "(${report.sandboxPriceSamples}) · ${RuFormat.signedMoney(Money(it, CurrencyCode.RUB))}")
                    appendLine("Для BUY сравниваем с сохранением денег, для SELL — с удержанием бумаг. " +
                        "Сумма по идеям без комиссий, налогов и выплат. Чистый результат неизвестен.")
                }
            }
            renderRecommendations(snapshot.recommendations)
        }
    }

    private fun StringBuilder.renderObservation(row: RecommendationReport) {
        appendLine("<b>${escapeHtml(row.code)} · Наблюдение</b> · ${RuFormat.date(row.issuedDate)}")
        appendLine("Причина · ${escapeHtml(row.thesis)}")
        appendLine("Контраргумент · ${escapeHtml(row.counterArgument)}")
        appendLine("Неопределённость · ${escapeHtml(row.uncertainty)}")
        fun group(title: String, facts: List<RecommendationFactReport>) {
            if (facts.isEmpty()) return
            appendLine("<b>$title</b>")
            for (fact in facts) {
                val code = fact.instrumentCode?.let { "${escapeHtml(it)} · " }.orEmpty()
                appendLine("• $code${escapeHtml(fact.label)} · ${escapeHtml(fact.displayValue)} · " +
                    "${escapeHtml(fact.sourceLabel)} ${RuFormat.date(fact.date)}")
            }
        }
        if (row.supportingFacts.isEmpty()) appendLine("Нет подтверждённых фактов для этого выпуска.")
        group("По этой бумаге", row.supportingFacts)
        group("Общие показатели", row.contextFacts)
        group("Для сравнения", row.comparisonFacts)
        appendLine()
    }

    private fun StringBuilder.renderRecommendations(rows: List<RecommendationReport>) {
        if (rows.isEmpty()) return
        val title = if (rows.any { it.currentStatus == "OBSERVATION" }) "Карточки за период" else "Детализация рекомендаций"
        appendLine("\n<b>$title</b>")
        rows.forEach { row ->
            if (row.currentStatus == "OBSERVATION") {
                renderObservation(row)
                return@forEach
            }
            val status = when (row.currentStatus) {
                "EXPIRED" -> "Срок истёк"
                "INVALIDATED" -> "Условие отмены выполнено"
                "EXECUTED" -> "Исполнена"
                "CANCELLED" -> "Отменена"
                else -> row.currentStatus
            }
            append("<b>${escapeHtml(row.code)} · ${row.action.name}</b> · ${escapeHtml(status)}\n")
            append("Версия · ${row.version}${row.previousRunId?.let { ", после выпуска #$it" } ?: ""}\n")
            append("Тезис · ${escapeHtml(row.thesis)}\n")
            row.valuation?.let { append("Оценка · ${escapeHtml(it)}\n") }
            append("Факты · ${row.sourceFactIds.joinToString(", ").ifBlank { "нет" }}\n")
            append("Контраргумент · ${escapeHtml(row.counterArgument)}\n")
            append("Неопределённость · ${escapeHtml(row.uncertainty)}\n")
            row.forecastReturn?.let {
                val measure = if (row.priceOnly) "Изменение цены с НКД с учётом направления, без выплат" else "Изменение цены по направлению"
                append("$measure · ${formatPercent(it)}\n")
            }
            if (row.noEntry) {
                if (row.currentStatus == "EXECUTED") appendLine("На исходном счёте сделка исполнена.")
                appendLine("В песочнице не подтверждены цена и дата исполнения до горизонта оценки. Идея исключена из статистики точности.")
            }
            if (row.unverifiedUnits) {
                appendLine("Цены не сравниваются из-за дробления или отсутствия проверенной истории дроблений.")
            } else if (row.evaluationStatus == EvaluationStatus.INSUFFICIENT_DATA.name) {
                appendLine("Для оценки недостаточно данных.")
            }
            row.benchmarkReturn?.let { appendLine("Изменение индекса по направлению · ${formatPercent(it)}") }
            row.forecastExcess?.let { appendLine("Разница с индексом · ${formatPoints(it)}") }
            row.hit?.let { appendLine("Направление цены угадано · ${if (it) "да" else "нет"}") }
            row.benchmarkHit?.let { appendLine("Лучше индекса по направлению · ${if (it) "да" else "нет"}") }
            row.sandboxPriceAdvantageRub?.let {
                appendLine("Песочница · разница с бездействием по цене без выплат и расходов · ${RuFormat.signedMoney(Money(it, CurrencyCode.RUB))}")
            }
            row.maxDrawdown?.let { append("Просадка · ${formatPercent(it)}\n") }
            append("Горизонт · ${row.horizonDays} дн. · до ${RuFormat.date(row.validUntil)}\n")
            if (row.entryConditions.isNotEmpty()) append("Вход · ${row.entryConditions.joinToString("; ") { escapeHtml(it) }}\n")
            if (row.cancellationConditions.isNotEmpty()) append("Отмена · ${row.cancellationConditions.joinToString("; ") { escapeHtml(it) }}\n")
            row.positionLots?.let { lots ->
                append("Позиция · $lots лот.${row.lotSize?.let { " по $it шт." } ?: ""}\n")
            }
            row.amountRub?.let { append("Сумма · ${RuFormat.money(Money(it, CurrencyCode.RUB))}\n") }
            row.maxBudgetRub?.let { append("Максимальный бюджет · ${RuFormat.money(Money(it, CurrencyCode.RUB))}\n") }
            if (row.policyBlocks.isNotEmpty()) append("Ограничения политики · ${row.policyBlocks.joinToString(", ") { escapeHtml(it) }}\n")
            if (row.policyConstraints.isNotEmpty()) append("Параметры политики · ${row.policyConstraints.joinToString(", ") { escapeHtml(it) }}\n")
            if (row.sandboxExecutions.isEmpty()) append("Sandbox · нет результата\n")
            row.sandboxExecutions.forEach { execution ->
                append("Sandbox · ${execution.status}, лоты ${execution.executedLots}/${execution.requestedLots}, fill ${formatPercent(execution.fillRatio)}")
                execution.adverseSlippage?.let { append(", slippage ${formatPercent(it)}") }
                append("\n")
            }
            append("Источники · ${row.sourceFactIds.joinToString(", ").ifBlank { "нет" }}\n\n")
        }
    }

    private fun recommendationReport(
        item: IssuedRecommendation,
        through: LocalDate,
        orders: List<ru.enzolu.invest.domain.port.ShadowOrder>,
        evaluation: RecommendationEvaluation?,
        history: List<IssuedRecommendation>,
        unverifiedUnits: Boolean,
    ): RecommendationReport {
        val draft = item.draft
        val terms = draft.trade
        val observation = if (item.runId > 0) observations?.forRecommendation(item.key) else null
        val evidence = observation?.facts.orEmpty().take(40)
        // The execution account belongs to the sandbox. Source account IDs live in a different scope.
        val executions = if (item.runId > 0 && terms != null) orders.map(::executionReport) else emptyList()
        val status = item.closeReason?.name ?: when {
            !item.official && draft.isReviewWatch -> "OBSERVATION"
            draft.blocks.isNotEmpty() -> "BLOCKED"
            item.cancelled -> "CANCELLED"
            item.triggered -> "TRIGGERED"
            executions.isNotEmpty() -> executions.map { "SANDBOX_${it.status}" }.distinct().joinToString(",")
            draft.validUntil < through -> "EXPIRED"
            else -> "ACTIVE"
        }
        val watch = observation?.takeIf { status == "OBSERVATION" }
        val cited = (evidence + watch?.contextFacts.orEmpty() + watch?.comparisonFacts.orEmpty().map { it.fact })
            .associateBy { it.id }
        fun statement(saved: EvidenceStatement?, fallback: String): String {
            if (status != "OBSERVATION") return fallback
            val text = saved ?: EvidenceStatement(fallback, draft.evidence)
            return boundSingleLine(expandFactText(text) { cited[it]?.let(::formatValue) }, 700)
        }
        return RecommendationReport(
            issuedDate = item.date,
            runId = item.runId,
            version = item.version,
            previousRunId = item.previousRunId,
            code = draft.code,
            action = draft.action,
            stance = draft.thesis.stance,
            thesis = statement(watch?.entry?.reason, draft.thesis.businessView),
            valuation = draft.thesis.valuationView,
            supportingFacts = evidence.map(::factReport),
            sourceFactIds = draft.evidence,
            contextFacts = watch?.contextFacts.orEmpty().map(::factReport),
            comparisonFacts = watch?.comparisonFacts.orEmpty().map { factReport(it.fact).copy(instrumentCode = it.instrumentCode) },
            counterArgument = statement(watch?.entry?.counterArgument, draft.counterArgument),
            uncertainty = statement(watch?.entry?.uncertainty, draft.uncertainty),
            horizonDays = draft.thesis.horizonDays,
            validUntil = draft.validUntil,
            entryConditions = terms?.entryConditions().orEmpty(),
            cancellationConditions = terms?.cancellationConditions().orEmpty(),
            requestedLots = terms?.requestedLots?.toLong(),
            positionLots = terms?.lots?.toLong(),
            lotSize = terms?.lotSize,
            amountRub = terms?.amountRub,
            maxBudgetRub = terms?.maxBudgetRub,
            policyBlocks = draft.blocks.sorted(),
            policyConstraints = terms?.let {
                buildList {
                    add("maxBudgetRub=${it.maxBudgetRub.toPlainString()}")
                    add("cashAfterRub=${it.cashAfterRub.toPlainString()}")
                    if (it.draft) add("DRAFT_POLICY")
                }
            }.orEmpty(),
            policyDraft = terms?.draft,
            currentStatus = status,
            sandboxExecutions = executions,
            forecastReturn = evaluation?.forecast?.asset,
            benchmarkReturn = evaluation?.forecast?.benchmark,
            forecastExcess = evaluation?.forecast?.excess,
            hit = evaluation?.hit,
            benchmarkHit = evaluation?.benchmarkHit,
            noEntry = evaluation?.noEntry == true,
            sandboxPriceAdvantageRub = evaluation?.sandboxPriceAdvantageRub,
            unverifiedUnits = unverifiedUnits,
            maxDrawdown = evaluation?.maxDrawdown,
            evaluationStatus = evaluation?.status?.name,
            priceOnly = terms?.bond == true,
            officialOrdinal = terms?.ordinal?.takeIf { item.official && it in 4..6 && evidence.isNotEmpty() },
            history = history.sortedBy { it.date }.takeLast(MAX_HISTORY_VERSIONS).map {
                RecommendationVersionReport(it.date, it.runId, it.version, it.draft.action, it.draft.thesis.businessView)
            },
        )
    }

    private fun StringBuilder.renderSlices(title: String, slices: List<EvaluationSlice>) {
        if (slices.isEmpty()) return
        append("$title\n")
        slices.forEach { slice ->
            append("${slice.key} · ${slice.ready}/${slice.total}")
            slice.averageReturn?.let { append(", по направлению ${formatPercent(it)}") }
            slice.averageExcess?.let { append(", к индексу ${formatPoints(it)}") }
            slice.hitRate?.let { append(", направление угадано ${formatPercent(it)}") }
            slice.benchmarkHitRate?.let { append(", лучше индекса ${formatPercent(it)} (из ${slice.benchmarkSamples})") }
            slice.averageDrawdown?.let { append(", просадка ${formatPercent(it)}") }
            append("\n")
        }
    }

    private fun factReport(fact: Fact): RecommendationFactReport {
        val (value, unit) = when (val typed = fact.value) {
            is FactValue.Decimal -> typed.amount.toPlainString() + (typed.currency?.let { " ${it.code}" } ?: "") to typed.unit.name
            is FactValue.Day -> typed.date.toString() to "DATE"
        }
        return RecommendationFactReport(fact.id, fact.metric.name, value, unit, fact.date, fact.source.name,
            label = boundSingleLine(observationFactLabel(fact), 96), displayValue = formatValue(fact),
            sourceLabel = sourceLabel(fact.source))
    }

    private fun ShadowOrder.executionQuality() = ShadowExecutionEvaluator.evaluate(this)

    private fun executionReport(order: ru.enzolu.invest.domain.port.ShadowOrder): RecommendationExecutionReport {
        val quality = order.executionQuality()
        return RecommendationExecutionReport(
            recommendationRunId = order.recommendationRunId,
            status = order.status.name,
            requestedLots = order.requestedLots,
            executedLots = order.executedLots,
            fillRatio = quality.fillRatio,
            adverseSlippage = quality.adverseSlippage,
            referencePrice = order.referencePrice,
            executedPrice = order.executedPrice,
        )
    }

    private fun ru.enzolu.invest.domain.digest.TradeTerms.entryConditions(): List<String> = buildList {
        onEvent?.let { add("подтверждение события ${it.name}") }
        val priceLevels = levels ?: return@buildList
        val min = priceLevels.min
        val max = priceLevels.max
        if (min != null && max != null) add("цена ${min.toPlainString()}–${max.toPlainString()} RUB")
    }

    private fun ru.enzolu.invest.domain.digest.TradeTerms.cancellationConditions(): List<String> = buildList {
        invalidateOn?.let { add("подтверждение события ${it.name}") }
        levels?.below?.let { add("цена ниже ${it.toPlainString()} RUB") }
        levels?.above?.let { add("цена выше ${it.toPlainString()} RUB") }
    }

    private fun executionSnapshot(orders: List<ru.enzolu.invest.domain.port.ShadowOrder>): ExecutionQualitySnapshot {
        val planned = orders.count { it.status == ru.enzolu.invest.domain.port.ShadowOrderStatus.PLANNED }
        val qualities = orders.filter { it.status != ru.enzolu.invest.domain.port.ShadowOrderStatus.PLANNED }.map { order ->
            order.executionQuality()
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

    private fun formatPoints(value: BigDecimal): String = RuFormat.pp(Pp(value.movePointRight(2)))

    private fun ru.enzolu.invest.domain.instrument.InstrumentType.evaluationClass() = when (this) {
        ru.enzolu.invest.domain.instrument.InstrumentType.SHARE -> "SHARE"
        ru.enzolu.invest.domain.instrument.InstrumentType.BOND -> "BOND"
        ru.enzolu.invest.domain.instrument.InstrumentType.ETF -> "FUND"
        ru.enzolu.invest.domain.instrument.InstrumentType.CURRENCY -> "CURRENCY"
    }

    private companion object {
        const val SCALE = 12
        const val MAX_HISTORY_VERSIONS = 20
    }
}
