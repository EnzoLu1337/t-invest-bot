package ru.enzolu.invest.config

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.digest.review.PortfolioReviewService

data class OperationalComponent(
    val state: String,
    val observedAt: Instant? = null,
    val ageSeconds: Long? = null,
    val detail: String? = null,
    val warnings: List<String> = emptyList(),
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

internal fun normalizedOperationalWarnings(warnings: Iterable<String>): List<String> =
    warnings.filter { it.isNotBlank() }.distinct().take(8)

/** Small in-process state registry used to expose the last scheduler and collection outcome. */
class OperationalStatusRegistry(private val clock: Clock) {
    private val states = ConcurrentHashMap<String, OperationalJobSnapshot>()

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
) {
    fun read(): OperationalStatus {
        val now = clock.instant()
        val today = now.moscowDate()
        val reviewStatus = reviewStatus(now)
        val components = listOf(
            portfolioStatus(now), marketStatus(now), digestStatus(now), syncStatus(now),
            researchStatus(now, today), sandboxStatus(), aiStatus(now, today), reviewStatus,
        )
        val warnings = normalizedOperationalWarnings(components.flatMap { component ->
            component.warnings + component.detail.orEmpty().takeIf {
                component.state in setOf("FAILED", "STALE", "INCOMPLETE", "UNAVAILABLE", "LIMIT", "BLOCKED")
            }.orEmpty()
        })
        val overall = when {
            components.any { it.state == "FAILED" } -> "FAILED"
            components.any { it.state in setOf("STALE", "INCOMPLETE", "UNAVAILABLE", "LIMIT", "BLOCKED") || it.warnings.isNotEmpty() } -> "WARNING"
            else -> "OK"
        }
        return OperationalStatus(now, overall, components[0], components[1], components[2], components[3],
            components[4], components[5], components[6], warnings, components[7])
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
        val required = mutableListOf(
            "IMOEX" to "SNDX", "MCFTR" to "RTSI", "RGBI" to "SNDX", "MOEXFN" to "SNDX",
            "CNYRUB_TOM" to "CETS",
        )
        supportedInstrumentSeries(
            stored.flatMap { it.instruments.values }.distinctBy { it.uid }
                .map { it.ticker to it.classCode },
        ).forEach(required::add)
        val dates = required.map { (secid, board) -> market.bars.latestDate(secid, board) }
        val macroDates = listOf(
            market.keyRates.latestDate(), market.fxRates.latestDate(), market.gCurve.latestDates(1).firstOrNull(),
        )
        val all = (dates + macroDates).filterNotNull()
        if (all.isEmpty()) return OperationalComponent("UNAVAILABLE", detail = "Нет сохранённых рыночных данных")
        val missing = dates.count { it == null }
        val observed = all.minOrNull()!!.atStartOfDay(MOSCOW).toInstant()
        val freshness = dated(observed, now, Duration.ofHours(54), "")
        val detail = marketStatusDetail(dates.size - missing, dates.size, freshness.state) +
            if (missing > 0) ", отсутствуют $missing" else ""
        val base = freshness.copy(detail = detail)
        return if (missing > 0 && base.state == "FRESH") base.copy(state = "INCOMPLETE",
            detail = "${dates.size - missing}/${dates.size} серий, отсутствуют $missing") else base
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
        val detail = "${report.coverage.name}, решений ${report.decisions.size}, попытка ${report.attempt}" +
            report.blockedReason?.let { "; $it" }.orEmpty()
        return OperationalComponent(state, report.capturedAt, age(report.capturedAt, now), detail, report.gaps.take(MAX_WARNINGS))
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
        append("${escapeHtml(label)} · ${escapeHtml(component.state)}")
        component.ageSeconds?.let { append(" · возраст ${formatAge(it)}") }
        component.detail?.let { append(" · ${escapeHtml(it)}") }
        append("\n")
    }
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
