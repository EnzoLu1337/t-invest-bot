package ru.enzolu.invest.config

import ru.enzolu.invest.telegram.CheckCommand
import ru.enzolu.invest.telegram.DigestCommand
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckService
import java.net.http.HttpClient
import java.net.URI
import java.time.Clock
import ru.enzolu.invest.digest.render.costReport
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.ProviderBudgetSource
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.llm.CallMeter
import ru.enzolu.invest.llm.OmniRouteKeyRate
import ru.enzolu.invest.llm.OmniRouteIdeas
import ru.enzolu.invest.assistant.Assistant
import ru.enzolu.invest.assistant.StoredTools
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.domain.port.DialogueMemory
import ru.enzolu.invest.domain.port.LastIssue
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.llm.OmniRouteAssistant
import ru.enzolu.invest.llm.OmniRouteToolRouter
import ru.enzolu.invest.domain.port.MacroCalendar
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.WeeklyCalendar
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.SecurityInfoRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.digest.render.WatchCommand
import java.time.Duration
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.client.JdkClientHttpRequestFactory
import org.springframework.web.client.RestClient
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.analysis.policyResearchSignals
import ru.enzolu.invest.digest.analysis.ResearchEvents
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.port.FinancialObservations
import ru.enzolu.invest.digest.analysis.FinancialMonitor
import ru.enzolu.invest.digest.analysis.FundamentalsMonitor
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource
import ru.enzolu.invest.digest.analysis.CandidateInsights
import ru.enzolu.invest.domain.port.CandidateFeeds
import ru.enzolu.invest.domain.port.PublicShareFigures
import ru.enzolu.invest.digest.analysis.CandidateResearch
import ru.enzolu.invest.domain.port.CandidateBoard
import ru.enzolu.invest.domain.port.CandidateReviews
import ru.enzolu.invest.digest.analysis.BondScreener
import ru.enzolu.invest.digest.analysis.FundScreener
import ru.enzolu.invest.domain.port.FundCatalogue
import ru.enzolu.invest.domain.port.FundScreens
import ru.enzolu.invest.digest.collect.IssueRatingSync
import ru.enzolu.invest.domain.port.BondBoard
import ru.enzolu.invest.domain.port.BondCatalogue
import ru.enzolu.invest.domain.port.ListingDescriptions
import ru.enzolu.invest.domain.port.BondScreens
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.digest.analysis.ShareScreener
import ru.enzolu.invest.digest.render.ShareIdeas
import ru.enzolu.invest.digest.evaluation.RecommendationEvaluationReport
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.BroadMarketIndex
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.ShareMetrics
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.ConsensusSource
import ru.enzolu.invest.schedule.FinancialReviewJob
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.render.MarketRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.telegram.CommandRouter
import ru.enzolu.invest.telegram.ReviewCommand
import ru.enzolu.invest.telegram.CorporateCommand
import ru.enzolu.invest.telegram.MarketCommand
import ru.enzolu.invest.telegram.PortfolioCommand
import ru.enzolu.invest.telegram.TelegramPoller
import ru.enzolu.invest.telegram.api.RestTelegramApi
import ru.enzolu.invest.telegram.api.TelegramApi

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = ["invest.telegram.enabled"], matchIfMissing = true)
class TelegramConfig {
    @Bean
    fun telegramApi(properties: TelegramProperties): TelegramApi {
        val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
        val requestFactory = JdkClientHttpRequestFactory(http).apply {
            // Must exceed the long-poll timeout, or every idle poll ends in a read timeout.
            setReadTimeout(Duration.ofSeconds(POLL_TIMEOUT_SECONDS + 20L))
        }
        return RestTelegramApi(RestClient.builder().requestFactory(requestFactory), properties.baseUrl, properties.botToken)
    }

    @Bean
    fun financialMonitor(pages: ResearchPages, history: FinancialObservations, clock: Clock) =
        FinancialMonitor(pages, history, clock)

    @Bean
    fun fundamentalsMonitor(source: FundamentalsSource, history: FundamentalsHistory, clock: Clock,
        consensus: ConsensusSource) = FundamentalsMonitor(source, history, clock, consensus)

    @Bean
    fun bondScreener(catalogue: BondCatalogue, board: BondBoard, descriptions: ListingDescriptions, market: MoexPort,
        ratings: IssueRatingSync?, history: IssueRatingRepository, clock: Clock) =
        BondScreener(catalogue, board, market::gCurve,
            { descriptions.listingInfo(it.ticker, requireNotNull(it.isin)) },
            { issue, from, till -> market.history(MoexMarket.BONDS, issue.classCode, issue.ticker, from, till) },
            ratings?.let { it::refreshCandidate }, { history.latest(setOf(it), clock.instant())[it] }, clock)

    @Bean
    fun fundScreener(catalogue: FundCatalogue, descriptions: ListingDescriptions, market: MoexPort) =
        FundScreener(catalogue, descriptions) { code, from, till ->
            market.history(MoexMarket.SHARES, "TQBR", code, from, till)
        }

    @Bean
    fun candidateInsights(feeds: CandidateFeeds, news: NewsSource, figures: PublicShareFigures,
        clock: Clock, pages: ResearchPages, reports: FinancialObservations) =
        CandidateInsights(feeds, news, figures, clock, reports::recent, pages::mirror)

    @Bean
    fun shareIdeas(meter: CallMeter, route: OmniRouteProperties, insights: CandidateInsights, reviews: CandidateReviews, board: CandidateBoard,
        funds: FundScreens, fundScreen: FundScreener,
        bonds: BondScreens, bondScreen: BondScreener, store: MarketStore,
        sync: PortfolioSync, watchlist: Watchlist, analysis: PortfolioAnalysis,
        history: ShareScreens, index: BroadMarketIndex, metrics: ShareMetrics, market: MoexPort,
        actions: InstrumentActionsSource, clock: Clock, overrides: OverridesSource,
        lifecycle: ru.enzolu.invest.domain.port.CandidateLifecycle) = ShareIdeas(sync::storedAccounts, watchlist::entries,
        { analysis.analyze(it).policy }, history,
        ShareScreener(index, metrics, market::securityInfo, { code, from, till ->
            market.history(MoexMarket.SHARES, "TQBR", code, from, till)
        }, actions), clock, { task -> Thread.ofVirtual().name("weekly-screen").start(task) }, overrides,
        bonds, bondScreen, store.bondSchedules::findBySecids, funds, fundScreen,
        CandidateResearch(reviews, board, clock), insights,
        if (route.ideasEnabled) {
            try {
                OmniRouteIdeas(URI(route.baseUrl), route.apiKey, route.effectiveIdeasModel, route.ideasReasoningEffort, meter)
            } catch (_: Exception) {
                throw IllegalArgumentException("OmniRoute ideas configuration is invalid")
            }
        } else null, lifecycle, watchlist, storedCurve = store.gCurve::findOn)

    @Bean
    fun financialReviewJob(ideas: ShareIdeas, monitor: FinancialMonitor, fundamentals: FundamentalsMonitor,
        sync: PortfolioSync, watchlist: Watchlist, digest: DailyDigestProperties,
        @Value(FinancialReviewJob.FINANCIALS_CRON) financialsCron: String) = FinancialReviewJob(
        monitor::refresh, { fundamentals.refresh(sync.latestStored(), watchlist.entries()) },
        { ideas.report(start = true) }, digest.automaticEnabled, financialsCron,
    )

    @Bean
    fun researchCommand(
        ideas: ShareIdeas, sync: PortfolioSync, analysis: PortfolioAnalysis, clock: Clock,
        fundamentals: FundamentalsMonitor, monitor: FinancialMonitor, events: CbrEvents, info: SecurityInfoRepository,
        market: MarketStore, ratings: IssueRatingHistory, checks: CorporateEventsRepository,
        meter: CallMeter, route: OmniRouteProperties, news: NewsSource, pages: ResearchPages, watchlist: Watchlist, broker: BrokerPort,
        corporate: ObjectProvider<CorporateCommand>, history: ResearchHistory, schedule: MarketProperties,
        archive: MacroCalendar,
    ): ResearchCommand {
        val search = if (route.enabled) {
            try {
                OmniRouteKeyRate(URI(route.baseUrl), route.apiKey, route.model, meter)
            } catch (_: Exception) {
                throw IllegalArgumentException("OmniRoute configuration is invalid")
            }
        } else null
        return ResearchCommand(
            sync::latestStored, WatchCommand(watchlist, broker::watchInstrument),
            shareIdeas = ideas, fundamentals = fundamentals, monitor = monitor, cbr = events, clock = clock, moves = analysis::priceMoves, pages = pages, source = news,
            policySignals = { analyses, _ -> analyses.flatMap { it.policyResearchSignals() } },
            history = history,
            archive = archive,
            weekly = WeeklyCalendar(schedule.cpiDay, schedule.cpiTime, schedule.auctionDay,
                schedule.cpiMoves, schedule.auctionMoves),
            events = ResearchEvents(market.bondSchedules::findBySecids,
                if (corporate.getIfAvailable() != null) checks::history else null, market, ratings),
            keySearch = search,
            macroSearch = search?.let { it::findMacroArticles },
            issuers = { codes -> info.findBySecids(codes).associate { it.secid to it.emitterId } },
        )
    }

    @Bean
    fun assistant(memory: DialogueMemory, route: OmniRouteProperties, meter: CallMeter, clock: Clock,
        sync: PortfolioSync, analysis: PortfolioAnalysis, renderer: PortfolioRenderer,
        overview: MarketOverview, market: MarketRenderer, calendar: ObjectProvider<CorporateCalendar>,
        watch: Watchlist, issue: LastIssue, history: RecommendationHistory, research: ResearchCommand,
        ideas: ShareIdeas,
    ): Assistant {
        val tools = StoredTools(clock, sync::latestStored, analysis::analyze, { renderer.render(it, false) },
            { market.render(overview.snapshot()) },
            calendar.getIfAvailable()?.let { service -> { service.read(sync.storedAccounts(), clock.instant()) } },
            watch::entries, issue, history, research::researchSymbol,
            { ideas.candidateLifecycleLines(clock.instant()) })
        val model = if (route.assistantEnabled) OmniRouteAssistant(URI(route.baseUrl), route.apiKey,
            route.assistantModel.ifBlank { route.model }, route.deepModel.ifBlank { route.model },
            route.deepReasoningEffort, meter) else null
        val router = if (route.assistantRouterEnabled) OmniRouteToolRouter(URI(route.baseUrl), route.apiKey,
            route.assistantModel.ifBlank { route.model }, meter) else null
        return Assistant(memory, tools::read, model, router)
    }

    @Bean
    fun commandRouter(assistant: Assistant, ledger: LlmLedger, route: OmniRouteProperties, budgetSource: ObjectProvider<ProviderBudgetSource>, research: ResearchCommand, sync: PortfolioSync, analysis: PortfolioAnalysis, report: PortfolioReport,
        renderer: PortfolioRenderer, overview: MarketOverview, marketRenderer: MarketRenderer,
        checkService: CheckService, checkRenderer: CheckRenderer, clock: Clock,
        observations: ObservationHistory, daily: DailyDigestRenderer, evaluation: RecommendationEvaluationReport,
        operational: OperationalStatusService,
        digest: ObjectProvider<DigestCommand>, corporate: ObjectProvider<CorporateCommand>,
        shadow: ObjectProvider<ShadowOrderService>,
        review: ObjectProvider<ReviewCommand>,
    ) = CommandRouter(
        PortfolioCommand(
            live = sync::syncAll,
            stored = sync::latestStored,
            analyze = analysis::analyze,
            report = report,
            plain = renderer,
        ),
        MarketCommand(overview::snapshot, marketRenderer),
        CheckCommand(checkService::check, checkRenderer),
        digest.getIfAvailable(),
        corporate.getIfAvailable(),
        clock,
        checkService::suggestions,
        research,
        assistant = assistant::ask,
        why = { number, day ->
            observations.find(number, day)?.let(daily::explain)
                ?: "Разбор №$number не найден в ${if (day == null) "последней" else "указанной"} официальной сводке. Проверьте номер и дату выпуска."
        },
        cost = {
            val day = clock.instant().moscowDate()
            costReport(day, route.maxCallsPerDay, ledger.calls(day), budgetSource.getIfAvailable()?.read())
        },
        evaluation = evaluation::render,
        status = { operational.read().renderTelegram() },
        shadow = shadow.getIfAvailable()?.let { it::run },
        review = review.getIfAvailable(),
    )

    @Bean(initMethod = "start", destroyMethod = "close")
    fun telegramPoller(api: TelegramApi, router: CommandRouter, properties: TelegramProperties,
        web: WebAppProperties): TelegramPoller {
        require(properties.botToken.isNotBlank()) { "TELEGRAM_BOT_TOKEN is not set" }
        require(properties.chatId != 0L) { "TELEGRAM_CHAT_ID is not set" }
        return TelegramPoller(api, router, properties.chatId, POLL_TIMEOUT_SECONDS, web.menuButton())
    }
    private companion object { const val POLL_TIMEOUT_SECONDS = 50 }
}
