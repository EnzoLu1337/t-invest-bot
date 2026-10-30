package ru.enzolu.invest.schedule

import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.port.BrokerException

/**
 * Stores the evening portfolio snapshot on weekdays (spec deviation 4: no T-API trading calendar yet).
 * Plan 3 replaces this with the digest run, which collects through the same [PortfolioSync].
 */
@Component
class DailySnapshotJob(private val sync: PortfolioSync) {

    @Scheduled(cron = "0 5 19 * * MON-FRI", zone = "Europe/Moscow")
    fun run() {
        val synced = try {
            sync.syncAll()
        } catch (e: BrokerException) {
            log.error("Daily snapshot failed: {}", e.message)
            return
        }
        synced.forEach {
            if (it.consistency.ok) {
                log.info("Snapshot stored for account {}: {} positions, {} operations synced",
                    it.account.id, it.snapshot.positions.size, it.savedOperations)
            } else {
                log.warn("Snapshot stored for account {} with consistency problems: {}", it.account.id, it.consistency.problems)
            }
        }
    }

    private companion object { val log = LoggerFactory.getLogger(DailySnapshotJob::class.java) }
}
