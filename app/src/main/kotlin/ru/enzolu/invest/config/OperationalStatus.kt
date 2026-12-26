package ru.enzolu.invest.config

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import ru.enzolu.invest.digest.collect.IssueRatingSync
import ru.enzolu.invest.digest.collect.RatingCoverage
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.CloseObservation
import ru.enzolu.invest.digest.collect.closeObservation
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.digest.render.ratingStageLabel
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.digest.render.ScreenOutcome
import ru.enzolu.invest.digest.render.ScreenState

data class OperationalComponent(
    val state: String,
    val observedAt: Instant? = null,
    val ageSeconds: Long? = null,
    val detail: String? = null,
    val warnings: List<String> = emptyList(),
    val runId: Long? = null,
    val title: String? = null,
    val ratingCoverage: RatingCoverage? = null,
)

data class OperationalStatus(
    val generatedAt: Instant,
    val overall: String,
    val portfolio: OperationalComponent,
    val marketData: OperationalComponent,
    val digest: OperationalComponent,
    val synchronization: OperationalComponent,
    val research: OperationalComponent,
    val sandboxExecutor: OperationalComponent,
    val ai: OperationalComponent,
    val warnings: List<String>,
    val review: OperationalComponent = OperationalComponent("DISABLED", detail = "Ревью ещё не запускалось"),
    val weeklySelection: ScreenOutcome? = null,
    val ratings: OperationalComponent? = null,
)

data class OperationalJobSnapshot(
    val state: String = "IDLE",
    val enabled: Boolean = true,
    val startedAt: Instant? = null,
    val completedAt: Instant? = null,
    val detail: String? = null,
    val warnings: List<String> = emptyList(),
)

internal fun supportedInstrumentSeries(instruments: Iterable<Pair<String, String>>): List<Pair<String, String>> =
    instruments.filter { (_, board) -> MoexMarket.ofBoard(board) != null }.distinct()

internal fun marketStatusDetail(available: Int, total: Int, state: String): String =
    if (state == "STALE") "$available/$total серий, рыночные данные устарели" else "$available/$total серий"

internal fun exchangeStatus(
    now: Instant, closes: List<CloseObservation>, keyRate: LocalDate?, fx: LocalDate?, curve: LocalDate?,
): OperationalComponent {
    val today = now.moscowDate()
    val missing = closes.filterNot { it.ready }
    val observed = (closes.map { it.stored } + listOf(keyRate, fx, curve))
        .filterNotNull().minOrNull()?.atStartOfDay(MOSCOW)?.toInstant()
    val warnings = buildList {
        val recent = today.minusDays(2)..today
        if (keyRate == null || keyRate !in recent) add("Нет актуальной ключевой ставки ЦБ")
        if (fx == null || fx !in recent) add("Нет актуальных курсов ЦБ")
        if (curve == null || curve !in MarketCalendar.previousTradingDay(today)..today) add("Нет актуальной кривой доходности")
        addAll(missing.map { it.warning() }.distinct())
    }
    val state = when {
        observed == null -> "UNAVAILABLE"
        missing.any { it.stored == null } || keyRate == null || fx == null || curve == null -> "INCOMPLETE"
        warnings.isNotEmpty() -> "STALE"
        else -> "FRESH"
    }
    val detail = marketStatusDetail(closes.size - missing.size, closes.size, state) + missing.firstOrNull()?.let {
        " · ${it.warning()}"
    }.orEmpty()
    return OperationalComponent(state, observed, observed?.let { Duration.between(it, now).seconds.coerceAtLeast(0) },
        detail, warnings.take(8))
}

internal fun normalizedOperationalWarnings(warnings: Iterable<String>): List<String> =
    warnings.filter { it.isNotBlank() }.distinct().take(8)

private fun Map<RatingStage, Int>.ratingLabels() = entries.sortedBy { it.key }.joinToString(", ") { (stage, count) ->
    "${ratingStageLabel(stage)} · $count"
}

private fun RatingCoverage.outcomes(problemsOnly: Boolean): String = buildList {
    val selected = if (problemsOnly) stages.filterKeys { it.failed || it == RatingStage.AGENCY_BUDGET } else stages
    if (selected.isNotEmpty()) add(selected.ratingLabels())
    if (unknownErrors > 0) add("${ratingStageLabel(null)} · $unknownErrors")
}.joinToString(", ")

private const val RATING_WORKER_FAILURE = "Не удалось обновить рейтинги"

private fun RatingCoverage.warning(today: LocalDate, workerFailed: Boolean): String = buildList {
    add(if (workerFailed) RATING_WORKER_FAILURE else "Рейтинги")
    if (checked < required) add("Сегодня без запроса · ${required - checked}")
    outcomes(problemsOnly = true).takeIf { it.isNotEmpty() }?.let { add("По последним проверкам · $it") }
    if (checked > successful) {
        add("Бот проверяет выпуск не чаще раза в день. После сегодняшнего сбоя повторный поиск возможен " +
            "с ${RuFormat.date(today.plusDays(1))} МСК. Проверить выпуск по ISIN можно на ratings.cbr.ru.")
    }
}.joinToString(" · ")

internal fun ratingStatus(coverage: RatingCoverage, worker: OperationalJobSnapshot, now: Instant): OperationalComponent {
    val state = when {
        worker.state == "FAILED" -> "FAILED"
        coverage.required == 0 -> "IDLE"
        coverage.successful < coverage.required || coverage.unknownErrors > 0 ||
            coverage.stages.keys.any { it.failed || it == RatingStage.AGENCY_BUDGET } -> "INCOMPLETE"
        worker.state == "RUNNING" -> "RUNNING"
        else -> "SUCCESS"
    }
    val formatter = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    fun stamp(value: Instant?) = value?.let { "${formatter.format(it)} МСК" } ?: "нет данных"
    val detail = buildList {
        if (worker.state == "FAILED") add(RATING_WORKER_FAILURE)
        if (worker.state == "RUNNING") add("Идёт проверка")
        if (coverage.required == 0) {
            add("В портфеле нет выпусков для проверки")
            return@buildList
        }
        add("Запросы сегодня · ${coverage.checked}/${coverage.required}")
        add("Успешных поисков в реестре · ${coverage.successful}")
        if (coverage.checked < coverage.required) add("Сегодня без запроса · ${coverage.required - coverage.checked}")
        if (coverage.missing > 0) add("Без истории проверок · ${coverage.missing}")
        add("С действующим подтверждением агентства · ${coverage.confirmed}")
        coverage.outcomes(problemsOnly = false).takeIf { it.isNotEmpty() }?.let { add("Последние результаты · $it") }
        add("Последняя попытка · ${stamp(coverage.lastAttempt)}")
        add("Последний успешный поиск · ${stamp(coverage.lastSuccess)}")
        coverage.oldestProofAgeSeconds?.let { add("Возраст старейшего подтверждения · ${formatAge(it)}") }
    }.joinToString(" · ")
    return OperationalComponent(state, coverage.lastAttempt, coverage.lastAttempt?.let { Duration.between(it, now).seconds },
        detail, ratingCoverage = coverage)
}

internal fun operationalState(components: List<OperationalComponent>, screenWarning: String?): String = when {
    components.any { it.state == "FAILED" } -> "FAILED"
    screenWarning != null -> "WARNING"
    components.any { it.state in setOf("STALE", "INCOMPLETE", "UNAVAILABLE", "LIMIT", "BLOCKED") || it.warnings.isNotEmpty() } -> "WARNING"
    else -> "OK"
}

/** Small in-process state registry used to expose the last scheduler and collection outcome. */
class OperationalStatusRegistry(private val clock: Clock) {
    private val states = ConcurrentHashMap<String, OperationalJobSnapshot>()

    fun recordRatings(counts: Map<RatingStage, Int>) {
        val detail = counts.ratingLabels()
        val state = if (counts.keys.any { it.failed || it == RatingStage.AGENCY_BUDGET }) "INCOMPLETE" else "SUCCESS"
        states["ratings"] = OperationalJobSnapshot(state, completedAt = clock.instant(), detail = detail)
    }

    fun start(name: String, enabled: Boolean = true) {
        states[name] = OperationalJobSnapshot("RUNNING", enabled, clock.instant(), states[name]?.completedAt,
            states[name]?.detail, states[name]?.warnings.orEmpty())
    }

    fun success(name: String, detail: String? = null, warnings: List<String> = emptyList()) {
        val previous = states[name]
        states[name] = OperationalJobSnapshot("SUCCESS", previous?.enabled ?: true, previous?.startedAt,
            clock.instant(), detail, warnings.take(MAX_WARNINGS))
    }

    fun failure(name: String, detail: String) {
        val previous = states[name]
        states[name] = OperationalJobSnapshot("FAILED", previous?.enabled ?: true, previous?.startedAt,
            clock.instant(), detail.take(MAX_DETAIL), previous?.warnings.orEmpty())
    }

    fun disabled(name: String) {
        states[name] = OperationalJobSnapshot("DISABLED", false)
    }

    fun snapshot(name: String): OperationalJobSnapshot = states[name] ?: OperationalJobSnapshot()

    private companion object {
        const val MAX_WARNINGS = 8
        const val MAX_DETAIL = 160
    }
}

class OperationalStatusService(
    private val portfolio: PortfolioSync,
    private val market: MarketStore,
    private val research: () -> ResearchHistory?,
    private val issue: LastIssue,
    private val ledger: LlmLedger,
    private val registry: OperationalStatusRegistry,
    private val clock: Clock,
    private val automaticDigestEnabled: Boolean,
    private val routeProperties: OmniRouteProperties,
    private val tinvestProperties: TinvestProperties,
    private val collectionScheduled: Boolean,
    private val review: () -> PortfolioReviewService? = { null },
    private val selection: () -> ScreenOutcome? = { null },
    private val ratingSync: IssueRatingSync? = null,
) {
    fun read(): OperationalStatus {
        val now = clock.instant()
        val today = now.moscowDate()
        val reviewStatus = reviewStatus(now)
        val weekly = selection()
        val screenWarning = weekly?.takeIf {
            it.state in setOf(ScreenState.PARTIAL, ScreenState.SOURCE_FAILED, ScreenState.INPUT_INCOMPLETE)
        }?.let { "Недельный отбор · ${it.detail}" }
        val ratings = if (ratingSync == null) {
            OperationalComponent("DISABLED", detail = "Проверка рейтингов отключена")
        } else {
            val worker = registry.snapshot("ratings")
            try {
                ratingStatus(ratingSync.coverage(portfolio.latestStored(), now), worker, now)
            } catch (_: RuntimeException) {
                OperationalComponent(if (worker.state == "FAILED") "FAILED" else "UNAVAILABLE",
                    detail = "История проверки рейтингов недоступна")
            }
        }
        val components = listOf(
            portfolioStatus(now), marketStatus(now), digestStatus(now), syncStatus(now),
            researchStatus(now, today), sandboxStatus(), aiStatus(now, today), reviewStatus,
        )
        // Per-series market warnings alone can fill the entire warning list.
        val ratingWarning = when (ratings.state) {
            "INCOMPLETE", "FAILED" ->
                ratings.ratingCoverage?.warning(today, workerFailed = ratings.state == "FAILED") ?: ratings.detail
            "UNAVAILABLE" -> ratings.detail
            else -> null
        }
        val warnings = normalizedOperationalWarnings(listOfNotNull(ratingWarning) + components.flatMap { component ->
            component.warnings + component.detail.orEmpty().takeIf {
                component.state in setOf("FAILED", "STALE", "INCOMPLETE", "UNAVAILABLE", "LIMIT", "BLOCKED")
            }.orEmpty()
        } + listOfNotNull(screenWarning))
        val overall = operationalState(components + ratings, screenWarning)
        return OperationalStatus(now, overall, components[0], components[1], components[2], components[3],
            components[4], components[5], components[6], warnings, components[7], weekly, ratings)
    }

    private fun portfolioStatus(now: Instant): OperationalComponent {
        val accounts = runCatching {
            portfolio.storedAccounts().filter {
                it.account.active && it.account.kind == AccountKind.REAL && it.account.brokerType != BrokerAccountType.DFA
            }
        }.getOrNull() ?: return OperationalComponent("UNAVAILABLE", detail = "Портфель недоступен")
        val snapshots = accounts.mapNotNull { it.sync?.snapshot }
        val observed = snapshots.minOfOrNull { it.takenAt }
            ?: return OperationalComponent("UNAVAILABLE", detail = "Нет сохранённых снимков портфеля")
        val today = now.moscowDate()
        val age = age(observed, now)
        return when {
            snapshots.size < accounts.size -> OperationalComponent("INCOMPLETE", observed, age, "Не у всех счетов есть снимки")
            snapshots.any { it.tradingDate > today || it.takenAt > now } ->
                OperationalComponent("INCOMPLETE", observed, age, "Есть снимок с датой в будущем")
            snapshots.any { it.tradingDate < today } ->
                OperationalComponent("STALE", observed, age, "Для сводки нужен снимок за сегодня по Москве · /portfolio")
            else -> OperationalComponent("FRESH", observed, age, "${snapshots.size} счёт.")
        }
    }

    private fun marketStatus(now: Instant): OperationalComponent {
        val stored = runCatching { portfolio.latestStored() }.getOrElse {
            return OperationalComponent("UNAVAILABLE", detail = "Позиции для оценки рынка недоступны")
        }
        val positions = stored.flatMap { account ->
            account.snapshot.positions.mapNotNull { account.instruments[it.instrumentUid] }
        }
        val required = (MarketDataSync.INDICES + MarketDataSync.CNY_RUB +
            positions.mapNotNull(MarketDataSync::seriesOf)).distinct()
        val closes = required.map { it.closeObservation(now, market.bars.latestDate(it.secid, it.board)) }
        return exchangeStatus(now, closes, market.keyRates.latestDate(), market.fxRates.latestDate(),
            market.gCurve.latestDates(1).firstOrNull())

    }

    private fun digestStatus(now: Instant): OperationalComponent {
        val published = issue.lastPublishedAt() ?: issue.firstPart()?.day?.atStartOfDay(MOSCOW)?.toInstant()
        val scheduler = registry.snapshot("digest")
        if (scheduler.state == "FAILED") {
            return OperationalComponent("FAILED", scheduler.completedAt, scheduler.completedAt?.let { age(it, now) },
                scheduler.detail ?: "Планировщик сводки завершился с ошибкой", scheduler.warnings)
        }
        val base = if (published == null) {
            OperationalComponent("UNAVAILABLE", detail = "Официальная сводка ещё не доставлена")
        } else dated(published, now, Duration.ofHours(30), "Последняя официальная сводка")
        val schedulerDetail = if (automaticDigestEnabled) "автосводка включена" else "автосводка отключена"
        return base.copy(detail = listOfNotNull(base.detail, schedulerDetail,
            scheduler.detail?.let { "планировщик: $it" }).joinToString("; "), warnings = scheduler.warnings)
    }

    private fun syncStatus(now: Instant): OperationalComponent {
        val states = listOf("portfolio-sync", "market-sync").map(registry::snapshot)
        val scheduleWarning = if (!collectionScheduled && automaticDigestEnabled)
            "Автосводка включена, но сбор портфеля и рынка по расписанию отключён" else null
        val warnings = (listOfNotNull(scheduleWarning) + states.flatMap { it.warnings }).take(MAX_WARNINGS)
        val state = when {
            states.any { it.state == "FAILED" } -> "FAILED"
            states.any { it.state == "RUNNING" } -> "RUNNING"
            states.any { it.state == "SUCCESS" } -> "SUCCESS"
            !collectionScheduled -> "DISABLED"
            else -> "IDLE"
        }
        val latest = states.mapNotNull { it.completedAt }.maxOrNull()
        val details = states.mapNotNull { it.detail } + listOfNotNull("Сбор по расписанию отключён".takeUnless { collectionScheduled })
        return OperationalComponent(state, latest, latest?.let { age(it, now) },
            details.joinToString("; ").ifBlank { "Сбор данных ещё не запускался" }, warnings)
    }

    private fun researchStatus(now: Instant, today: LocalDate): OperationalComponent {
        val source = research() ?: return OperationalComponent("DISABLED", detail = "Контур research отключён")
        val uids = runCatching { portfolio.latestStored().flatMap { it.snapshot.positions }.map { it.instrumentUid }.toSet() }
            .getOrElse { return OperationalComponent("UNAVAILABLE", detail = "Портфель для research недоступен") }
        if (uids.isEmpty()) return OperationalComponent("UNAVAILABLE", detail = "Нет позиций для research")
        val latest = runCatching { source.latest(uids, today).values.maxOrNull() }.getOrNull()
            ?: return OperationalComponent("UNAVAILABLE", detail = "Нет завершённых research-проверок")
        return dated(latest.atStartOfDay(MOSCOW).toInstant(), now, Duration.ofDays(2), "Последняя проверка research")
    }

    private fun sandboxStatus(): OperationalComponent {
        if (!tinvestProperties.sandboxEnabled) return OperationalComponent("DISABLED", detail = "Sandbox отключён")
        val job = registry.snapshot("sandbox-executor")
        return if (!tinvestProperties.sandboxAutomaticEnabled) {
            OperationalComponent("IDLE", detail = "Автоматический executor отключён, ручной режим доступен")
        } else OperationalComponent(job.state, job.completedAt ?: job.startedAt, detail = job.detail, warnings = job.warnings)
    }

    private fun aiStatus(now: Instant, today: LocalDate): OperationalComponent {
        if (!routeProperties.enabled) return OperationalComponent("DISABLED", detail = "OmniRoute отключён")
        val calls = runCatching { ledger.calls(today) }.getOrElse {
            return OperationalComponent("UNAVAILABLE", detail = "Лимит AI недоступен")
        }
        val limit = routeProperties.maxCallsPerDay
        val state = if (limit > 0 && calls.size >= limit) "LIMIT" else "OK"
        return OperationalComponent(state, now, 0, "${calls.size}/$limit запросов сегодня")
    }

    private fun reviewStatus(now: Instant): OperationalComponent {
        val report = runCatching { review()?.latest() }.getOrNull()
            ?: return OperationalComponent("DISABLED", detail = "Ревью ещё не запускалось")
        val state = when (report.status) {
            ru.enzolu.invest.domain.review.ReviewRunStatus.RUNNING -> "RUNNING"
            ru.enzolu.invest.domain.review.ReviewRunStatus.SUCCEEDED -> "SUCCESS"
            ru.enzolu.invest.domain.review.ReviewRunStatus.BLOCKED -> "BLOCKED"
            ru.enzolu.invest.domain.review.ReviewRunStatus.FAILED -> "FAILED"
        }
        val display = report.display
        return OperationalComponent(state, report.capturedAt, age(report.capturedAt, now), display.summary(report.attempt),
            report.gaps.take(MAX_WARNINGS), runId = report.runId, title = display.title)
    }

    private fun dated(observed: Instant, now: Instant, staleAfter: Duration, detail: String): OperationalComponent {
        val age = age(observed, now)
        return OperationalComponent(if (age > staleAfter.seconds) "STALE" else "FRESH", observed, age, detail)
    }

    private fun age(observed: Instant, now: Instant) = maxOf(0, Duration.between(observed, now).seconds)

    private companion object { const val MAX_WARNINGS = 8 }
}

fun OperationalStatus.renderTelegram(): String = buildString {
    append("<b>Операционный статус</b> · ${escapeHtml(overall)}\n")
    listOf(
        "Портфель" to portfolio, "Рынок" to marketData, "Сводка" to digest,
        "Синхронизация" to synchronization, "Research" to research,
        "Sandbox executor" to sandboxExecutor, "AI" to ai, "Ревью" to review,
    ).forEach { (label, component) ->
        append(escapeHtml(component.title ?: "$label · ${component.state}"))
        component.ageSeconds?.let { append(" · возраст ${formatAge(it)}") }
        component.detail?.let { append(" · ${escapeHtml(it)}") }
        append("\n")
    }
    ratings?.let { append("Рейтинги · ${escapeHtml(it.state)} · ${escapeHtml(it.detail.orEmpty())}\n") }
    weeklySelection?.let { append("Недельный отбор · ${escapeHtml(it.detail)}\n") }
    if (warnings.isNotEmpty()) {
        append("\n<b>Предупреждения</b>\n")
        warnings.forEach { append("• ${escapeHtml(it)}\n") }
    }
}

private fun formatAge(seconds: Long): String = when {
    seconds < 60 -> "${seconds}с"
    seconds < 3600 -> "${seconds / 60}м"
    else -> "${seconds / 3600}ч"
}
