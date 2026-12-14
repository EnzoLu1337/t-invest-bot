package ru.enzolu.invest.schedule

import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.logging.Logger
import org.springframework.beans.factory.DisposableBean
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled

/** Owns the worker so neither readiness nor Boot's collection scheduler waits for broker I/O. */
class CorporateEventsJob(
    private val refresh: () -> Unit,
    private val worker: ExecutorService,
) : DisposableBean {
    private val busy = AtomicBoolean()
    private val log = Logger.getLogger(javaClass.name)

    @EventListener(ApplicationReadyEvent::class)
    fun ready() = enqueue()

    @Scheduled(cron = "\${invest.corporate-events.cron:0 9 19 * * *}", zone = "Europe/Moscow")
    fun scheduled() = enqueue()

    private fun enqueue() {
        if (!busy.compareAndSet(false, true)) return
        try {
            worker.execute {
                try { refresh() }
                catch (e: InterruptedException) { Thread.currentThread().interrupt() }
                catch (e: Exception) { log.warning("Corporate refresh: ${e.javaClass.simpleName}") }
                finally { busy.set(false) }
            }
        } catch (e: RejectedExecutionException) { busy.set(false) }
    }

    override fun destroy() {
        worker.shutdownNow()
        busy.set(false)
    }
}
