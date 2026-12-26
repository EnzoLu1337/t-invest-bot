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
import ru.enzolu.invest.config.OperationalStatusRegistry
import ru.enzolu.invest.config.marketDataRestClientBuilder
import ru.enzolu.invest.domain.port.RatingStage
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
    fun issueRatingJob(portfolio: PortfolioSync, ratings: IssueRatingSync, registry: OperationalStatusRegistry) =
        IssueRatingJob(registry) { ratings.refresh(portfolio.latestStored()) }
}

/** Never block the collection scheduler with browser I/O. */
class IssueRatingJob(
    private val registry: OperationalStatusRegistry,
    private val load: () -> Map<RatingStage, Int>,
) : DisposableBean {
    internal fun refreshStored(): Int {
        registry.start("ratings")
        val counts = try {
            load()
        } catch (e: Exception) {
            registry.failure("ratings", "Не удалось обновить рейтинги")
            throw e
        }
        if (counts.isEmpty()) registry.success("ratings") else registry.recordRatings(counts)
        return counts.filterKeys { it.failed }.values.sum()
    }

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
            } catch (_: Exception) {
                log.warn("Issue rating update failed")
            } finally {
                running.set(false)
            }
        }
    }

    override fun destroy() { worker.shutdownNow() }
}
