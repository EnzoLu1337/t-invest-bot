package ru.enzolu.invest.schedule

import java.time.Clock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import ru.enzolu.invest.config.marketDataRestClientBuilder
import ru.enzolu.invest.digest.collect.IssueRatingSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.marketdata.cbr.CbrIssueRatings

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["invest.ratings.enabled"], havingValue = "true")
class IssueRatingConfig {
    @Bean
    fun issueRatingSource(@Value("\${invest.ratings.browser-url}") url: String): IssueRatingSource =
        CbrIssueRatings(marketDataRestClientBuilder(), url)

    @Bean
    fun issueRatingSync(source: IssueRatingSource, repository: IssueRatingRepository, clock: Clock) =
        IssueRatingSync(source, repository, clock)

    @Bean
    fun issueRatingJob(portfolio: PortfolioSync, ratings: IssueRatingSync) =
        IssueRatingJob { ratings.refresh(portfolio.latestStored()) }
}

/** Never block the collection scheduler with browser I/O. */
class IssueRatingJob(internal val refreshStored: () -> Int) : DisposableBean {
    private val log = LoggerFactory.getLogger(javaClass)
    private val worker = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("issue-ratings").factory())
    private val running = AtomicBoolean()

    @EventListener(ApplicationReadyEvent::class)
    @Scheduled(cron = "\${invest.ratings.cron:0 8 19 * * *}", zone = "Europe/Moscow")
    fun submit() {
        if (!running.compareAndSet(false, true)) return
        worker.execute {
            try {
                log.info("Issue rating update: {} failed lookups", refreshStored())
            } catch (e: Exception) {
                log.warn("Issue rating update failed: {}", e.javaClass.simpleName)
            } finally {
                running.set(false)
            }
        }
    }

    override fun destroy() { worker.shutdownNow() }
}
