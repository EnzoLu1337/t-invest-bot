package ru.enzolu.invest.schedule

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.scheduling.annotation.Scheduled

/** Daily catch-up for missing weekly observations, isolated from the collection scheduler. */
class FinancialReviewJob(
    private val refreshPublic: () -> Int,
    private val refreshBroker: () -> Int,
    private val scheduleSelection: () -> Unit,
    automaticDigestEnabled: Boolean = false,
    financialsCron: String = Scheduled.CRON_DISABLED,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor(
        Thread.ofPlatform().daemon().name("financial-review").factory(),
    ),
) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val busy = AtomicBoolean()
    private val eveningEnabled = automaticDigestEnabled && financialsCron != Scheduled.CRON_DISABLED

    @Scheduled(cron = FINANCIALS_CRON, zone = "Europe/Moscow")
    fun submit() = enqueue(refreshFinancials = true)

    /** A fresh portfolio may now satisfy the weekly screen's own admission and retry rules. */
    @Scheduled(cron = "0 10 19 * * MON-FRI", zone = "Europe/Moscow")
    fun prepareDigest() {
        if (eveningEnabled) enqueue(refreshFinancials = false)
    }

    private fun enqueue(refreshFinancials: Boolean) {
        if (!busy.compareAndSet(false, true)) return
        try {
            worker.execute {
                try {
                    if (refreshFinancials) {
                        refresh("Weekly public financials", "issuers", refreshPublic)
                        if (Thread.currentThread().isInterrupted) return@execute
                        refresh("Weekly broker fundamentals", "listings", refreshBroker)
                    }
                    if (!Thread.currentThread().isInterrupted) scheduleSelection()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (e: Exception) {
                    log.warn("Weekly ideas screen failed: {}", e.javaClass.simpleName)
                } finally {
                    busy.set(false)
                }
            }
        } catch (_: RejectedExecutionException) {
            busy.set(false)
        }
    }

    private fun refresh(source: String, unit: String, load: () -> Int) {
        try {
            log.info("{}: {} missing {}", source, load(), unit)
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            log.warn("{} failed: {}", source, e.javaClass.simpleName)
        }
    }

    override fun destroy() { worker.shutdownNow() }

    companion object {
        const val FINANCIALS_CRON = "\${invest.financials.cron:0 15 10 * * *}"
    }
}
