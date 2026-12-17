package ru.enzolu.invest.schedule

import java.util.concurrent.Executors
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.scheduling.annotation.Scheduled
import ru.enzolu.invest.digest.analysis.FinancialMonitor
import ru.enzolu.invest.digest.render.ShareIdeas

/** Daily catch-up for missing weekly observations, isolated from the collection scheduler. */
class FinancialReviewJob(private val monitor: FinancialMonitor, private val ideas: ShareIdeas,
    private val refreshBroker: () -> Int) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("financial-review").factory())

    @Scheduled(cron = "\${invest.financials.cron:0 15 10 * * *}", zone = "Europe/Moscow")
    fun submit() {
        worker.execute {
            try {
                log.info("Weekly public financials: {} missing issuers", monitor.refresh())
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
                ideas.report(start = true)
            } catch (e: Exception) {
                log.warn("Weekly share screen failed: {}", e.javaClass.simpleName)
            }
        }
    }

    override fun destroy() { worker.shutdownNow() }
}
