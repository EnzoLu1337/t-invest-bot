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

class WebRefreshService(
    private val portfolio: PortfolioSync,
    private val market: MarketDataSync,
    private val corporate: CorporateEventsSync?,
    private val clock: Clock,
    private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor(),
    private val cooldown: Duration = Duration.ofSeconds(30),
) : DisposableBean {
    private val busy = AtomicBoolean(false)
    @Volatile private var current: WebRefreshJob? = null
    @Volatile private var lastStarted: Instant? = null

    @Synchronized
    fun start(kind: String): WebRefreshJob {
        val parsed = runCatching { WebRefreshKind.valueOf(kind.uppercase()) }.getOrNull()
            ?: return WebRefreshJob("none", kind, "FAILED", clock.instant().toString(), detail = "Неизвестный тип обновления")
        val now = clock.instant()
        val existing = current
        if (busy.get() && existing != null) return existing
        val last = lastStarted
        if (last != null && now.isBefore(last.plus(cooldown))) {
            return WebRefreshJob("cooldown", parsed.name.lowercase(), "FAILED", last.toString(), completedAt = now.toString(), detail = "Повторное обновление временно ограничено")
        }
        if (parsed == WebRefreshKind.CALENDAR && corporate == null) {
            return WebRefreshJob("disabled", parsed.name.lowercase(), "UNAVAILABLE", now.toString(), completedAt = now.toString(), detail = "Контур корпоративных событий выключен")
        }
        val job = WebRefreshJob(UUID.randomUUID().toString(), parsed.name.lowercase(), "QUEUED", now.toString())
        current = job
        lastStarted = now
        busy.set(true)
        executor.submit { run(parsed, job) }
        return job
    }

    fun latest(): WebRefreshJob? = current

    private fun run(kind: WebRefreshKind, job: WebRefreshJob) {
        current = job.copy(state = "RUNNING")
        try {
            when (kind) {
                WebRefreshKind.PORTFOLIO -> current = job.copy(state = "SUCCESS", completedAt = clock.instant().toString(), detail = "Синхронизировано счетов: ${portfolio.syncAll().size}")
                WebRefreshKind.MARKET -> market.sync().let { result -> current = job.copy(state = if (result.warnings.isEmpty()) "SUCCESS" else "PARTIAL", completedAt = clock.instant().toString(), detail = "Сохранено баров: ${result.savedBars}", warnings = result.warnings) }
                WebRefreshKind.CALENDAR -> corporate!!.refresh().also { current = job.copy(state = "SUCCESS", completedAt = clock.instant().toString(), detail = "Проверка корпоративного календаря завершена") }
            }
        } catch (e: Exception) {
            current = job.copy(state = "FAILED", completedAt = clock.instant().toString(), detail = e.javaClass.simpleName)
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
