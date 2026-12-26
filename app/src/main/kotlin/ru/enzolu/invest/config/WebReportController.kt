package ru.enzolu.invest.config

import java.time.Clock
import java.time.LocalDate
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import ru.enzolu.invest.analytics.portfolio.VerifiedInterval
import ru.enzolu.invest.digest.render.IncomeGap
import ru.enzolu.invest.digest.collect.RatingCoverage
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth
import ru.enzolu.invest.domain.time.MOSCOW

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebReportController(
    private val auth: TelegramWebAppAuth,
    private val income: WebIncomeSource,
    private val evaluation: WebEvaluationSource,
    private val clock: Clock,
    private val status: WebStatusSource? = null,
) {
    @GetMapping("/income")
    fun income(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam(required = false) from: String?,
        @RequestParam(required = false) through: String?,
        @RequestParam(defaultValue = "summary") view: String = "summary",
        @RequestParam(defaultValue = "1") page: String = "1",
        @RequestParam(required = false) account: String? = null,
        @RequestParam(required = false) instrument: String? = null,
        @RequestParam(required = false) assetClass: String? = null,
        @RequestParam(required = false) status: String? = null,
    ): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val parsed = parseRange(from, through) ?: return ResponseEntity.badRequest().build()
        val index = page.toIntOrNull()?.takeIf { it >= 1 } ?: return ResponseEntity.badRequest().build()
        if (view !in INCOME_VIEWS) return ResponseEntity.badRequest().build()
        return safely {
            income.read(parsed.first, parsed.second).filtered(account, instrument, assetClass, status, view).withView(view, index)
        }
    }

    @GetMapping("/evaluation")
    fun evaluation(
        @RequestHeader("X-Telegram-Init-Data", required = false) initData: String?,
        @RequestParam(required = false) days: String?,
    ): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        val parsed = days?.toLongOrNull()?.takeIf { it in 1..3650 } ?: if (days == null) 365L else null
        return parsed?.let { safely { evaluation.read(it) } } ?: ResponseEntity.badRequest().build()
    }

    @GetMapping("/status")
    fun status(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (!authenticated(initData)) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return safely { checkNotNull(status).read() }
    }

    private fun authenticated(initData: String?) = initData != null && auth.authenticate(initData) != null

    private fun parseRange(from: String?, through: String?): Pair<LocalDate?, LocalDate>? = try {
        val end = through?.let(LocalDate::parse) ?: clock.instant().atZone(MOSCOW).toLocalDate()
        val start = from?.let(LocalDate::parse)
        if (end > clock.instant().atZone(MOSCOW).toLocalDate() || end < LocalDate.EPOCH ||
            start != null && (start < LocalDate.EPOCH || start > end)) null else start to end
    } catch (_: RuntimeException) {
        null
    }

    private fun safely(block: () -> Any): ResponseEntity<Any> = try {
        ResponseEntity.ok(block())
    } catch (_: RuntimeException) {
        ResponseEntity.internalServerError().build()
    }

    private fun WebIncomeResponse.withView(view: String, page: Int): WebIncomeResponse {
        val allRows = accounts.flatMap { it.securities }
        fun nonZero(value: String?) = (value?.toBigDecimalOrNull()?.signum() ?: 0) != 0
        val rows = when (view) {
            "winners" -> allRows.filter { it.gap == null && (it.total?.toBigDecimalOrNull()?.signum() ?: 0) > 0 }
            "losers" -> allRows.filter { it.gap == null && (it.total?.toBigDecimalOrNull()?.signum() ?: 0) < 0 }
            "dividends" -> allRows.filter { nonZero(it.dividends) }
            "coupons" -> allRows.filter { nonZero(it.coupons) }
            "taxes" -> allRows.filter { nonZero(it.taxes) }
            "fees" -> allRows.filter { nonZero(it.fees) }
            "expenses" -> allRows.filter { nonZero(it.taxes) || nonZero(it.fees) }
            else -> allRows
        }
        val selectedPeriods = when (view) {
            "days" -> periods.filter { it.granularity == "day" }
            "months" -> periods.filter { it.granularity == "month" }
            else -> emptyList()
        }
        val periodView = view == "days" || view == "months"
        val count = if (periodView) selectedPeriods.size else if (view == "summary") 0 else rows.size
        val pages = ((count + PAGE_SIZE - 1) / PAGE_SIZE).coerceAtLeast(1)
        val bounded = page.coerceAtMost(pages)
        val offset = (bounded - 1) * PAGE_SIZE
        return copy(view = view, page = bounded, pages = pages,
            rows = if (periodView) emptyList() else rows.drop(offset).take(PAGE_SIZE),
            periods = selectedPeriods.drop(offset).take(PAGE_SIZE))
    }

    private companion object {
        const val PAGE_SIZE = 25
        val INCOME_VIEWS = setOf("summary", "securities", "winners", "losers", "dividends", "coupons", "expenses", "taxes", "fees", "details", "days", "months")
    }
}

fun interface WebIncomeSource {
    fun read(from: LocalDate?, through: LocalDate): WebIncomeResponse
}

fun interface WebEvaluationSource {
    fun read(days: Long): WebEvaluationResponse
}

fun interface WebStatusSource {
    fun read(): WebOperationalStatus
}

data class WebOperationalStatus(
    val generatedAt: String,
    val overall: String,
    val portfolio: WebOperationalComponent,
    val marketData: WebOperationalComponent,
    val digest: WebOperationalComponent,
    val synchronization: WebOperationalComponent,
    val research: WebOperationalComponent,
    val sandboxExecutor: WebOperationalComponent,
    val ai: WebOperationalComponent,
    val warnings: List<String>,
    val review: WebOperationalComponent = WebOperationalComponent("DISABLED", null, null, "Ревью ещё не запускалось", emptyList()),
    val weeklySelection: ru.enzolu.invest.digest.render.ScreenOutcome? = null,
    val ratings: WebOperationalComponent? = null,
)

data class WebOperationalComponent(
    val state: String,
    val observedAt: String?,
    val ageSeconds: Long?,
    val detail: String?,
    val warnings: List<String>,
    val runId: Long? = null,
    val title: String? = null,
    val ratingCoverage: RatingCoverage? = null,
)

data class WebIncomeResponse(
    val from: String,
    val through: String,
    val accounts: List<WebIncomeAccount>,
    val view: String = "summary",
    val page: Int = 1,
    val pages: Int = 1,
    val rows: List<WebIncomeSecurity> = emptyList(),
    val periods: List<WebIncomePeriod> = emptyList(),
    val accountChoices: List<WebIncomeChoice> = emptyList(),
)

data class WebIncomeChoice(val ref: String, val label: String)

internal fun WebIncomeResponse.filtered(
    account: String?,
    instrument: String?,
    assetClass: String?,
    status: String?,
    view: String = this.view,
): WebIncomeResponse {
    val choices = accounts.mapNotNull { item -> item.accountRef?.let { WebIncomeChoice(it, item.label) } }
    val all = account == null || account == "all"
    val selected = when {
        all -> null
        account.isNullOrBlank() -> null
        account.startsWith("inc-") -> accounts.singleOrNull { it.accountRef == account }
        else -> accounts.singleOrNull { it.name == account || it.accountRef == account }
    }
    fun statusMatches(complete: Boolean): Boolean = when (status?.lowercase()) {
        null, "", "all" -> true
        "complete" -> complete
        "incomplete" -> !complete
        else -> false
    }
    fun WebIncomeSecurity.matches(): Boolean =
        (instrument.isNullOrBlank() || instrument == "all" || (ticker ?: name).orEmpty().contains(instrument, true)) &&
            (assetClass.isNullOrBlank() || assetClass == "all" || assetClass.equals(this.assetClass, true)) &&
            statusMatches(gap == null && total != null)
    val filtered = accounts.filter { (all || it === selected) && (view != "summary" || statusMatches(it.complete)) }
        .map { item -> item.copy(securities = item.securities.filter { it.matches() }) }
    val periods = periods.filter { period ->
        val belongs = when {
            all -> true
            selected == null -> false
            selected.accountRef != null -> period.accountRef == selected.accountRef
            else -> period.accountRef == null && period.account == selected.name
        }
        belongs && statusMatches(period.complete)
    }
    return copy(accounts = filtered, rows = emptyList(), periods = periods, accountChoices = choices)
}

data class WebIncomeAccount(
    val name: String,
    val takenAt: String?,
    val availableThrough: String?,
    val complete: Boolean,
    val currencies: List<WebIncomeCurrency>,
    val warning: String? = null,
    val securities: List<WebIncomeSecurity> = emptyList(),
    val accountRef: String? = null,
    val label: String = name,
    val gaps: List<IncomeGap> = emptyList(),
    val suggested: VerifiedInterval? = null,
)

data class WebIncomeCurrency(
    val currency: String,
    val dividends: String?,
    val coupons: String?,
    val taxes: String?,
    val fees: String?,
    val realized: String?,
    val unrealized: String?,
    val total: String?,
    val variationMargin: String? = null,
    val knownSubtotal: String? = null,
    val snapshotResult: String? = null,
    val openingAt: String? = null,
    val closingAt: String? = null,
    val unresolved: List<String> = emptyList(),
    val realizedPartial: Boolean = false,
    val unrealizedPartial: Boolean = false,
)

data class WebIncomeSecurity(
    val ticker: String?,
    val name: String?,
    val assetClass: String?,
    val currency: String,
    val quantity: String?,
    val opening: String?,
    val closing: String?,
    val realized: String?,
    val unrealized: String?,
    val total: String?,
    val gap: String?,
    val dividends: String? = null,
    val coupons: String? = null,
    val taxes: String? = null,
    val fees: String? = null,
    val account: String? = null,
    val accountRef: String? = null,
)

data class WebIncomePeriod(
    val account: String,
    val from: String,
    val through: String,
    val granularity: String,
    val complete: Boolean,
    val warning: String?,
    val currencies: List<WebIncomeCurrency>,
    val accountRef: String? = null,
    val gaps: List<IncomeGap> = emptyList(),
)

data class WebEvaluationResponse(
    val from: String,
    val through: String,
    val total: Int,
    val ready: Int,
    val pending: Int,
    val insufficientData: Int,
    val triggered: Int,
    val forecastExcess: String?,
    val signalExcess: String?,
    val missingInstruments: Int,
    val missingBars: Int,
    val shadowOrders: WebShadowExecution,
    val recommendations: List<WebRecommendationReport> = emptyList(),
    val forecastReturn: String? = null,
    val benchmarkReturn: String? = null,
    val hitRate: String? = null,
    val hits: Int = 0,
    val hitSamples: Int = 0,
    val priceOnly: Int = 0,
    val averageDrawdown: String? = null,
    val byAction: List<WebEvaluationSlice> = emptyList(),
    val byAssetClass: List<WebEvaluationSlice> = emptyList(),
    val benchmarkHitRate: String? = null,
    val benchmarkHits: Int = 0,
    val benchmarkSamples: Int = 0,
    val noEntry: Int = 0,
    val unverifiedUnits: Int = 0,
    val sandboxPriceSamples: Int = 0,
    val sandboxPriceAdvantageRub: String? = null,
)

data class WebRecommendationFact(
    val id: String,
    val metric: String,
    val value: String,
    val unit: String,
    val date: String,
    val source: String,
    val label: String = metric,
    val displayValue: String = value,
    val sourceLabel: String = source,
    val instrumentCode: String? = null,
)

data class WebRecommendationExecution(
    val recommendationRunId: Long,
    val status: String,
    val requestedLots: Long,
    val executedLots: Long,
    val fillRatio: String,
    val adverseSlippage: String?,
    val referencePrice: String,
    val executedPrice: String?,
)

data class WebRecommendationReport(
    val issuedDate: String,
    val runId: Long,
    val version: Int,
    val previousRunId: Long?,
    val code: String,
    val action: String,
    val stance: String,
    val thesis: String,
    val valuation: String?,
    val supportingFacts: List<WebRecommendationFact>,
    val sourceFactIds: List<String>,
    val counterArgument: String,
    val uncertainty: String,
    val horizonDays: Int,
    val validUntil: String,
    val entryConditions: List<String>,
    val cancellationConditions: List<String>,
    val requestedLots: Long?,
    val positionLots: Long?,
    val lotSize: Int?,
    val amountRub: String?,
    val maxBudgetRub: String?,
    val policyBlocks: List<String>,
    val policyConstraints: List<String>,
    val policyDraft: Boolean?,
    val currentStatus: String,
    val sandboxExecutions: List<WebRecommendationExecution>,
    val forecastReturn: String?,
    val benchmarkReturn: String?,
    val forecastExcess: String?,
    val hit: Boolean?,
    val maxDrawdown: String?,
    val evaluationStatus: String?,
    val history: List<WebRecommendationVersion>,
    val priceOnly: Boolean = false,
    val officialOrdinal: Int? = null,
    val contextFacts: List<WebRecommendationFact> = emptyList(),
    val comparisonFacts: List<WebRecommendationFact> = emptyList(),
    val benchmarkHit: Boolean? = null,
    val noEntry: Boolean = false,
    val unverifiedUnits: Boolean = false,
    val sandboxPriceAdvantageRub: String? = null,
)

data class WebRecommendationVersion(
    val issuedDate: String,
    val runId: Long,
    val version: Int,
    val action: String,
    val thesis: String,
)

data class WebEvaluationSlice(
    val key: String,
    val total: Int,
    val ready: Int,
    val averageReturn: String?,
    val averageExcess: String?,
    val hitRate: String?,
    val averageDrawdown: String?,
    val benchmarkHitRate: String? = null,
    val benchmarkSamples: Int = 0,
)

data class WebShadowExecution(
    val orders: Int,
    val planned: Int,
    val filled: Int,
    val partial: Int,
    val rejected: Int,
    val unknown: Int,
    val averageFillRatio: String?,
    val averageAdverseSlippage: String?,
)
