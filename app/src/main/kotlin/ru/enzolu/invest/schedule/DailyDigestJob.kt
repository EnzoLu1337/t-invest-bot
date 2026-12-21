package ru.enzolu.invest.schedule

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import org.springframework.scheduling.support.CronTrigger
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.config.OperationalStatusRegistry
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.time.MOSCOW

/** Recovery and optional automatic digest triggers, isolated from Boot's collection scheduler. */
class DailyDigestJob internal constructor(
    private val actions: DigestJobActions,
    private val automaticEnabled: Boolean,
    private val clock: Clock,
    private val schedulerFactory: () -> DigestJobScheduler,
    private val status: OperationalStatusRegistry? = null,
) : AutoCloseable {
    constructor(runner: DigestRunner, automaticEnabled: Boolean, clock: Clock,
        status: OperationalStatusRegistry? = null) : this(
        actions = object : DigestJobActions {
            override fun recover() = runner.recover()
            override fun automatic(kind: DigestRunKind) { runner.automatic(kind) }
        },
        automaticEnabled = automaticEnabled,
        clock = clock,
        schedulerFactory = { ThreadPoolDigestScheduler(clock) },
        status = status,
    )

    private val started = AtomicBoolean()
    @Volatile private var scheduler: DigestJobScheduler? = null

    @EventListener(ApplicationReadyEvent::class)
    internal fun onReady() = start()

    internal fun start() {
        if (!started.compareAndSet(false, true)) return
        val ownedScheduler = schedulerFactory()
        scheduler = ownedScheduler
        ownedScheduler.initialize()
        ownedScheduler.start {
            try {
                val recovered = safely("startup recovery") { actions.recover() }
                if (automaticEnabled && recovered) safely("startup digest") { actions.automatic(DigestRunKind.STARTUP) }
            } finally {
                ownedScheduler.fixedDelay(RECOVERY_DELAY) {
                    safely("digest recovery") { actions.recover() }
                }
                if (automaticEnabled) ownedScheduler.cron(SCHEDULE_CRON, MOSCOW) {
                    safely("scheduled digest") { actions.automatic(DigestRunKind.SCHEDULED) }
                }
            }
        }
    }

    override fun close() {
        scheduler?.close()
        scheduler = null
    }

    private fun safely(operation: String, block: () -> Unit): Boolean = try {
        status?.start("digest", automaticEnabled)
        block()
        status?.success("digest", operation)
        true
    } catch (e: Exception) {
        if (e is InterruptedException) Thread.currentThread().interrupt()
        log.error("Daily digest {} failed ({})", operation, e.javaClass.simpleName)
        status?.failure("digest", "$operation: ${e.javaClass.simpleName}")
        false
    }

    private companion object {
        val log = LoggerFactory.getLogger(DailyDigestJob::class.java)
        val RECOVERY_DELAY: Duration = Duration.ofSeconds(30)
        const val SCHEDULE_CRON = "0 15 19 * * MON-FRI"
    }
}

internal interface DigestJobActions {
    fun recover()
    fun automatic(kind: DigestRunKind)
}

internal interface DigestJobScheduler : AutoCloseable {
    fun initialize()
    fun start(task: () -> Unit)
    fun fixedDelay(delay: Duration, task: () -> Unit)
    fun cron(expression: String, zone: ZoneId, task: () -> Unit)
}

private class ThreadPoolDigestScheduler(private val clock: Clock) : DigestJobScheduler {
    private val scheduler = ThreadPoolTaskScheduler().apply {
        poolSize = 2
        setThreadNamePrefix("daily-digest-")
        setWaitForTasksToCompleteOnShutdown(false)
    }

    override fun initialize() = scheduler.initialize()

    override fun start(task: () -> Unit) {
        scheduler.schedule(Runnable(task), clock.instant())
    }

    override fun fixedDelay(delay: Duration, task: () -> Unit) {
        scheduler.scheduleWithFixedDelay(Runnable(task), delay)
    }

    override fun cron(expression: String, zone: ZoneId, task: () -> Unit) {
        scheduler.schedule(Runnable(task), CronTrigger(expression, zone))
    }

    override fun close() = scheduler.shutdown()
}
