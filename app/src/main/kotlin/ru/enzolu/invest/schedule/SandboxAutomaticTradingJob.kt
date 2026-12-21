package ru.enzolu.invest.schedule

import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler
import ru.enzolu.invest.config.AutomaticShadowRun
import ru.enzolu.invest.config.OperationalStatusRegistry

/** Runs the explicitly enabled sandbox experiment without exposing the production broker. */
class SandboxAutomaticTradingJob internal constructor(
    private val automaticEnabled: Boolean,
    private val action: () -> AutomaticShadowRun,
    private val clock: Clock,
    private val status: OperationalStatusRegistry? = null,
    private val schedulerFactory: () -> SandboxTradingScheduler = { ThreadPoolSandboxTradingScheduler(clock) },
) : AutoCloseable {
    private val started = AtomicBoolean()
    @Volatile private var scheduler: SandboxTradingScheduler? = null

    @EventListener(ApplicationReadyEvent::class)
    internal fun onReady() = start()

    internal fun start() {
        if (!automaticEnabled || !started.compareAndSet(false, true)) return
        val ownedScheduler = schedulerFactory()
        scheduler = ownedScheduler
        ownedScheduler.initialize()
        ownedScheduler.start { safelyRun() }
        ownedScheduler.fixedDelay(RUN_INTERVAL) { safelyRun() }
    }

    override fun close() {
        scheduler?.close()
        scheduler = null
    }

    private fun safelyRun() {
        status?.start("sandbox-executor", true)
        try {
            val result = action()
            status?.success("sandbox-executor", "submitted=${result.submitted}, skipped=${result.skipped}, reconciled=${result.reconciled}")
            logger.info("Automatic sandbox run completed: submitted={}, skipped={}, reconciled={}",
                result.submitted, result.skipped, result.reconciled)
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            status?.failure("sandbox-executor", e.javaClass.simpleName)
            logger.error("Automatic sandbox run failed ({})", e.javaClass.simpleName)
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(SandboxAutomaticTradingJob::class.java)
        val RUN_INTERVAL: Duration = Duration.ofMinutes(1)
    }
}

internal interface SandboxTradingScheduler : AutoCloseable {
    fun initialize()
    fun start(task: () -> Unit)
    fun fixedDelay(delay: Duration, task: () -> Unit)
}

private class ThreadPoolSandboxTradingScheduler(private val clock: Clock) : SandboxTradingScheduler {
    private val scheduler = ThreadPoolTaskScheduler().apply {
        poolSize = 1
        setThreadNamePrefix("sandbox-auto-")
        setWaitForTasksToCompleteOnShutdown(false)
    }

    override fun initialize() = scheduler.initialize()

    override fun start(task: () -> Unit) {
        scheduler.schedule(Runnable(task), clock.instant())
    }

    override fun fixedDelay(delay: Duration, task: () -> Unit) {
        scheduler.scheduleWithFixedDelay(Runnable(task), delay)
    }

    override fun close() = scheduler.shutdown()
}
