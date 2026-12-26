package ru.enzolu.invest.config

import io.grpc.ManagedChannel
import java.net.URI
import java.sql.DriverManager
import java.time.Clock
import javax.sql.DataSource
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.broker.tinvest.TinvestTradingCalendar
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.facts.StoredFactSheet
import ru.enzolu.invest.digest.facts.withSandboxContext
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.ShareIdeas
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.digest.run.DigestModelDiagnostics
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.domain.digest.ContextAvailability
import ru.enzolu.invest.domain.port.ProviderBudgetSource
import ru.enzolu.invest.llm.CallMeter
import ru.enzolu.invest.llm.OmniRouteBudgetClient
import ru.enzolu.invest.llm.OmniRouteDecisionAdapter
import ru.enzolu.invest.storage.digest.JdbcDigestRunStore
import ru.enzolu.invest.telegram.CorporateCommand
import ru.enzolu.invest.telegram.DigestCommand
import ru.enzolu.invest.telegram.Navigation
import ru.enzolu.invest.telegram.ReviewCommand
import ru.enzolu.invest.telegram.api.StrictTelegramDelivery

@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = ["invest.telegram.enabled"], matchIfMissing = true)
@EnableConfigurationProperties(DailyDigestProperties::class, OmniRouteProperties::class)
class DailyDigestConfig {
    @Bean
    @ConditionalOnBooleanProperty(name = ["invest.digest.omniroute.management-enabled"])
    fun providerBudgetSource(properties: OmniRouteProperties): ProviderBudgetSource {
        val base = try { URI(properties.baseUrl) } catch (_: Exception) {
            throw IllegalArgumentException("OmniRoute base URL is invalid")
        }
        return OmniRouteBudgetClient(base, properties.apiKeyId, properties.managementApiKey)
    }

    @Bean
    fun callMeter(ledger: LlmLedger, clock: Clock, properties: OmniRouteProperties) =
        CallMeter(ledger, clock, properties.maxCallsPerDay, properties.prices)

    @Bean
    fun digestSender(properties: TelegramProperties, corporate: ObjectProvider<CorporateCommand>): DigestSender {
        require(properties.botToken.isNotBlank()) { "TELEGRAM_BOT_TOKEN is not set" }
        require(properties.chatId != 0L) { "TELEGRAM_CHAT_ID is not set" }
        val buttons = if (properties.chatId > 0) {
            Navigation(digest = true, corporate = corporate.getIfAvailable() != null).digestButtons()
        } else null
        return StrictTelegramDelivery(properties.baseUrl, properties.botToken, properties.chatId, buttons = buttons)
    }

    @Bean
    fun digestCalendar(@Qualifier("tinvestChannel") channel: ManagedChannel): TradingCalendar =
        TinvestTradingCalendar(channel)

    @Bean
    fun digestRunStore(dataSource: DataSource, details: JdbcConnectionDetails): DigestRunStore =
        JdbcDigestRunStore(dataSource) {
            DriverManager.getConnection(details.jdbcUrl, details.username, details.password).also { connection ->
                if (!connection.autoCommit) {
                    connection.close()
                    throw IllegalStateException("Digest session connection must use auto-commit")
                }
            }
        }

    @Bean
    @ConditionalOnBooleanProperty(name = ["invest.digest.omniroute.enabled"])
    fun digestDecisionPort(properties: OmniRouteProperties, meter: CallMeter): DecisionPort {
        check(properties.enabled) { "OmniRoute port enabled without route setting" }
        val baseUrl = try {
            URI(properties.baseUrl)
        } catch (_: Exception) {
            throw IllegalArgumentException("OmniRoute base URL is invalid")
        }
        return try {
            OmniRouteDecisionAdapter(baseUrl, properties.apiKey, properties.model, meter = meter)
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("OmniRoute configuration is invalid")
        }
    }

    @Bean
    fun digestModelDiagnostics() = DigestModelDiagnostics()

    @Bean
    fun digestRunner(
        clock: Clock,
        store: DigestRunStore,
        history: ru.enzolu.invest.domain.port.RecommendationHistory,
        bars: ru.enzolu.invest.domain.port.MarketBarRepository,
        calendar: TradingCalendar,
        sync: PortfolioSync,
        analysis: PortfolioAnalysis,
        overview: MarketOverview,
        policy: ru.enzolu.invest.digest.policy.PolicySource,
        overrides: ru.enzolu.invest.digest.policy.OverridesSource,
        decisions: ObjectProvider<DecisionPort>,
        renderer: DailyDigestRenderer,
        research: ResearchCommand,
        properties: DailyDigestProperties,
        telegram: TelegramProperties,
        sender: DigestSender,
        fundamentals: FundamentalsHistory,
        corporateCalendar: CorporateCalendar?,
        ideas: ShareIdeas? = null,
        events: ru.enzolu.invest.domain.port.CorporateEventsRepository? = null,
        accounts: AccountRepository,
        shadowOrders: ShadowOrderRepository,
        sandboxPortfolio: ObjectProvider<SandboxPortfolioReader>,
        tinvest: TinvestProperties,
        diagnostics: DigestModelDiagnostics? = null,
    ): DigestRunner {
        val facts = StoredFactSheet(sync, analysis, overview, policy, overrides, corporateCalendar, fundamentals)
        val buildInput: (java.time.Instant) -> ru.enzolu.invest.digest.facts.DigestInput = { at ->
            val sheet = facts.build(at)
            val admitted = ideas?.candidateBuyContexts(at, sheet.accountRefsById).orEmpty()
            var screenMessage: String? = null
            val screened = ideas?.reviewCandidates(at, sheet.accountRefsById, admitted.values) {
                screenMessage = it.label
            }.orEmpty()
            val base = sheet.withCandidateBuyContexts(admitted).withReviewCandidates(screened, screenMessage)
            val today = at.atZone(java.time.ZoneId.of("Europe/Moscow")).toLocalDate()
            val orderResult = runCatching { shadowOrders.find(today.minusDays(30), today) }
            val accountResult = runCatching {
                accounts.findAllActive().filter { it.kind == ru.enzolu.invest.domain.portfolio.AccountKind.SANDBOX_SHADOW }
            }
            val active = accountResult.getOrDefault(emptyList())
            val rows = orderResult.getOrDefault(emptyList()).let { all ->
                if (active.size == 1) active.single().id?.let { accountId -> all.filter { it.accountId == accountId } }.orEmpty()
                else all
            }
            val reader = sandboxPortfolio.getIfAvailable()
            when {
                !tinvest.sandboxEnabled -> base.withSandboxContext(ContextAvailability.DISABLED, null, rows, at)
                accountResult.isFailure || orderResult.isFailure ->
                    base.withSandboxContext(ContextAvailability.INCOMPLETE, null, rows, at)
                active.isEmpty() -> base.withSandboxContext(ContextAvailability.NO_ACCOUNT, null, rows, at)
                active.size > 1 -> base.withSandboxContext(ContextAvailability.INCOMPLETE, null, rows, at)
                reader == null -> base.withSandboxContext(ContextAvailability.UNAVAILABLE, null, rows, at)
                else -> {
                    val portfolio = runCatching { reader.portfolio(active.single()) }.getOrNull()
                    val state = when {
                        portfolio == null -> ContextAvailability.UNAVAILABLE
                        portfolio.takenAt.isAfter(at) -> ContextAvailability.UNAVAILABLE
                        java.time.Duration.between(portfolio.takenAt, at).toHours() > 24 -> ContextAvailability.STALE
                        !portfolio.totalValueObserved || !portfolio.cashObserved -> ContextAvailability.INCOMPLETE
                        else -> ContextAvailability.FRESH
                    }
                    base.withSandboxContext(state, portfolio, rows, at)
                }
            }
        }
        val reviewService = PortfolioReviewService(clock, store, buildInput, decisions.getIfAvailable(), sender.destination,
            research = if (properties.researchEnabled && telegram.chatId > 0) research::digest else null,
            history = history, diagnostics = diagnostics)
        return DigestRunner(
            clock = clock,
            store = store,
            calendar = calendar,
            build = buildInput,
            history = history,
            bars = bars,
            events = events.takeIf { corporateCalendar != null },
            research = if (properties.researchEnabled && telegram.chatId > 0) research::digest else null,
            decide = decisions.getIfAvailable(),
            render = { input, role, outcome ->
                val lines = renderer.render(input, role, outcome).toMutableList()
                if (role == DigestRole.OFFICIAL) {
                    ideas?.candidateStatusLines(input.sheet.capturedAt)?.takeIf { it.isNotEmpty() }?.let { statuses ->
                        lines += "<b>Идеи вне портфеля</b>"
                        lines += statuses
                    }
                    ideas?.recordOfficialLifecycle(input.sheet.capturedAt)
                    research.archiveOfficialCalendar(input)
                }
                lines
            },
            manualCap = properties.manualCap,
            sender = sender,
            diagnostics = diagnostics,
            reviewService = reviewService,
        )
    }

    @Bean
    fun dailyDigestRenderer() = DailyDigestRenderer()

    @Bean
    fun digestCommand(sender: DigestSender, runner: DigestRunner, properties: DailyDigestProperties,
        diagnostics: DigestModelDiagnostics, clock: Clock) = DigestCommand(
        destination = sender.destination,
        testPreview = if (properties.testEnabled) runner::testPreview else null,
        fresh = if (properties.researchEnabled) runner::fresh else null,
        run = runner::manual,
        debug = { diagnostics.renderTelegram(clock.instant()) },
    )

    @Bean(destroyMethod = "close")
    fun dailyDigestJob(runner: DigestRunner, properties: DailyDigestProperties, clock: Clock,
        status: OperationalStatusRegistry) =
        ru.enzolu.invest.schedule.DailyDigestJob(runner, properties.automaticEnabled, clock, status)

    @Bean
    fun reviewCommand(runner: DigestRunner, clock: Clock, sync: PortfolioSync) =
        ReviewCommand(runner::review, clock, runner::latestReview) { runId, ref, instrumentRef ->
            resolveReviewAccount(sync, runner.portfolioReviewService(), runId, ref, instrumentRef)
        }

    @Bean
    fun portfolioReviewService(runner: DigestRunner) = runner.portfolioReviewService()
}
