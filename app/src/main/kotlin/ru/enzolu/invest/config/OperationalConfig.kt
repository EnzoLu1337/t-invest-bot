package ru.enzolu.invest.config

import java.time.Clock
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.Scheduled
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.IssueRatingSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.digest.review.PortfolioReviewService

@Configuration(proxyBeanMethods = false)
class OperationalConfig {
    @Bean
    fun operationalStatusRegistry(clock: Clock) = OperationalStatusRegistry(clock)

    @Bean
    fun operationalStatusService(
        portfolio: PortfolioSync,
        market: MarketStore,
        research: ObjectProvider<ResearchHistory>,
        issue: LastIssue,
        ledger: LlmLedger,
        registry: OperationalStatusRegistry,
        clock: Clock,
        digest: DailyDigestProperties,
        telegram: TelegramProperties,
        route: OmniRouteProperties,
        tinvest: TinvestProperties,
        review: ObjectProvider<PortfolioReviewService>,
        ideas: ObjectProvider<ru.enzolu.invest.digest.render.ShareIdeas>,
        ratingSync: IssueRatingSync?,
        @Value("\${invest.schedule.collection-cron:}") collectionCron: String,
    ) = OperationalStatusService(portfolio, market, { research.getIfAvailable() }, issue, ledger, registry, clock,
        telegram.enabled && digest.automaticEnabled, route, tinvest, collectionCron != Scheduled.CRON_DISABLED,
        { review.getIfAvailable() }, { ideas.getIfAvailable()?.lastScreen() }, ratingSync)
}
