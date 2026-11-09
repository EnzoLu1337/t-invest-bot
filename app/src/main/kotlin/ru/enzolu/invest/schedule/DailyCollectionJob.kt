package ru.enzolu.invest.schedule

import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import ru.enzolu.invest.config.MarketProperties
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.port.BrokerException

/**
 * Evening collection on weekdays (plan 2 deviation 4: no T-API trading calendar yet): the portfolio snapshot first,
 * because its positions define which instruments get market data, then market data. One failing step never skips
 * the other. The digest run (plan 5) replaces the schedule and reuses both steps.
 */
@Component
class DailyCollectionJob(
    private val portfolio: PortfolioSync,
    private val market: MarketDataSync,
    private val properties: MarketProperties,
) {

    /** 19:05 MSK on weekdays; `invest.schedule.collection-cron` overrides the cron and "-" disables it (app tests). */
    @Scheduled(cron = "\${invest.schedule.collection-cron:0 5 19 * * MON-FRI}", zone = "Europe/Moscow")
    fun run() {
        collectPortfolio()
        collectMarket()
    }

    /** The first start backfills about 400 days; a virtual thread keeps the bot answering meanwhile. */
    @EventListener(ApplicationReadyEvent::class)
    fun syncOnStartup() {
        if (properties.syncOnStartup) Thread.ofVirtual().name("market-startup-sync").start { collectMarket() }
    }

    private fun collectPortfolio() {
        val synced = try {
            portfolio.syncAll()
        } catch (e: BrokerException) {
            log.error("Daily snapshot failed: {}", e.message)
            return
        } catch (e: Exception) {
            log.error("Daily snapshot failed", e)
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

    private fun collectMarket() {
        try {
            market.sync()
        } catch (e: Exception) {
            log.error("Market data sync failed", e)
        }
    }

    private companion object { val log = LoggerFactory.getLogger(DailyCollectionJob::class.java) }
}
