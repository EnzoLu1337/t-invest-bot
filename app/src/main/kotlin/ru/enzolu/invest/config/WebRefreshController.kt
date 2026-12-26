package ru.enzolu.invest.config

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.beans.factory.DisposableBean
import ru.enzolu.invest.digest.collect.CorporateEventsSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

enum class WebRefreshKind { PORTFOLIO, MARKET, CALENDAR }

data class WebRefreshJob(
    val id: String,
    val kind: String,
    val state: String,
    val startedAt: String,
    val completedAt: String? = null,
    val detail: String? = null,
    val warnings: List<String> = emptyList(),
)

internal data class RefreshResult(val detail: String, val warnings: List<String> = emptyList(),
    val state: String = if (warnings.isEmpty()) "SUCCESS" else "PARTIAL")

internal fun calendarRefreshResult(summary: ru.enzolu.invest.digest.collect.CorporateRefreshSummary): RefreshResult {
    val detail = "Проверено источников календаря · ${summary.successful} из ${summary.required}"
    if (!summary.interrupted && summary.successful == summary.required) return RefreshResult(detail)
    val warning = if (summary.interrupted) "Проверка прервана" else "Часть данных календаря недоступна"
    return RefreshResult(detail, listOf(warning), if (summary.successful == 0) "FAILED" else "PARTIAL")
}

class WebRefreshService internal constructor(
    private val clock: Clock,
    private val executor: ExecutorService,
    private val work: Map<WebRefreshKind, () -> RefreshResult>,
    private val cooldown: Duration = Duration.ofSeconds(30),
) : DisposableBean {
    constructor(portfolio: PortfolioSync, market: MarketDataSync, corporate: CorporateEventsSync?, clock: Clock) :
        this(clock, Executors.newVirtualThreadPerTaskExecutor(), buildMap {
            put(WebRefreshKind.PORTFOLIO) { RefreshResult("Синхронизировано счетов · ${portfolio.syncAll().size}") }
            put(WebRefreshKind.MARKET) { market.sync().let { RefreshResult("Сохранено баров · ${it.savedBars}", it.warnings) } }
            if (corporate != null) put(WebRefreshKind.CALENDAR) {
                calendarRefreshResult(corporate.refreshSummary())
            }
        })

    private val busy = AtomicBoolean(false)
    @Volatile private var current: WebRefreshJob? = null
    @Volatile private var lastStarted: Instant? = null

    @Synchronized
    fun start(kind: String): WebRefreshJob {
        val parsed = runCatching { WebRefreshKind.valueOf(kind.uppercase()) }.getOrNull()
            ?: return WebRefreshJob("none", kind, "FAILED", clock.instant().toString(), detail = "Неизвестный тип обновления")
        val now = clock.instant()
        val existing = current
        if (busy.get() && existing != null) {
            if (existing.kind == parsed.name.lowercase()) return existing
            return WebRefreshJob("busy", parsed.name.lowercase(), "BUSY", now.toString(),
                detail = "Выполняется другое обновление")
        }
        val last = lastStarted
        if (last != null && now.isBefore(last.plus(cooldown))) {
            return WebRefreshJob("cooldown", parsed.name.lowercase(), "FAILED", last.toString(), completedAt = now.toString(), detail = "Повторное обновление временно ограничено")
        }
        if (parsed !in work) {
            return WebRefreshJob("disabled", parsed.name.lowercase(), "UNAVAILABLE", now.toString(), completedAt = now.toString(), detail = "Контур корпоративных событий выключен")
        }
        val job = WebRefreshJob(UUID.randomUUID().toString(), parsed.name.lowercase(), "QUEUED", now.toString())
        current = job
        lastStarted = now
        busy.set(true)
        try {
            executor.submit { run(parsed, job) }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            busy.set(false)
            return job.copy(state = "FAILED", completedAt = now.toString(), detail = "Не удалось запустить обновление")
                .also { current = it }
        }
        return job
    }

    fun latest(): WebRefreshJob? = current

    private fun run(kind: WebRefreshKind, job: WebRefreshJob) {
        current = job.copy(state = "RUNNING")
        try {
            val result = work.getValue(kind).invoke()
            current = job.copy(state = result.state, completedAt = clock.instant().toString(),
                detail = result.detail, warnings = result.warnings)
        } catch (_: Exception) {
            current = job.copy(state = "FAILED", completedAt = clock.instant().toString(), detail = "Обновление не удалось")
        } finally {
            busy.set(false)
        }
    }

    override fun destroy() { executor.shutdownNow() }
}

@RestController
@RequestMapping("/api/web")
@ConditionalOnProperty(name = ["invest.web.enabled"], havingValue = "true")
class WebRefreshController(private val auth: TelegramWebAppAuth, private val service: WebRefreshService) {
    @PostMapping("/refresh/{kind}")
    fun refresh(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?, @PathVariable kind: String): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.start(kind))
    }

    @GetMapping("/refresh")
    fun status(@RequestHeader("X-Telegram-Init-Data", required = false) initData: String?): ResponseEntity<Any> {
        if (initData == null || auth.authenticate(initData) == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(service.latest() ?: WebRefreshJob("none", "none", "IDLE", Instant.EPOCH.toString()))
    }
}
