package ru.enzolu.invest.schedule

import java.util.concurrent.Executors
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.scheduling.annotation.Scheduled

/** Daily catch-up for missing weekly observations, isolated from the collection scheduler. */
class FinancialReviewJob(
    private val refreshPublic: () -> Int,
    private val refreshBroker: () -> Int,
    private val scheduleSelection: () -> Unit,
) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("financial-review").factory())

    @Scheduled(cron = "\${invest.financials.cron:0 15 10 * * *}", zone = "Europe/Moscow")
    fun submit() {
        worker.execute {
            try {
                log.info("Weekly public financials: {} missing issuers", refreshPublic())
            } catch (e: Exception) {
                log.warn("Weekly public financials failed: {}", e.javaClass.simpleName)
            }
            if (Thread.currentThread().isInterrupted) return@execute
            try {
                log.info("Weekly broker fundamentals: {} missing listings", refreshBroker())
            } catch (e: Exception) {
                log.warn("Weekly broker fundamentals failed: {}", e.javaClass.simpleName)
            }
            if (Thread.currentThread().isInterrupted) return@execute
            try {
                scheduleSelection()
            } catch (e: Exception) {
                log.warn("Weekly ideas screen failed: {}", e.javaClass.simpleName)
            }
        }
    }

    override fun destroy() { worker.shutdownNow() }
}
