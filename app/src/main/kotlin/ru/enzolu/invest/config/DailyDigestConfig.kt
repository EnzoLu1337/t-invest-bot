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
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.ShareIdeas
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.port.DecisionPort
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.ProviderBudgetSource
import ru.enzolu.invest.llm.CallMeter
import ru.enzolu.invest.llm.OmniRouteBudgetClient
import ru.enzolu.invest.llm.OmniRouteDecisionAdapter
import ru.enzolu.invest.storage.digest.JdbcDigestRunStore
import ru.enzolu.invest.telegram.CorporateCommand
import ru.enzolu.invest.telegram.DigestCommand
import ru.enzolu.invest.telegram.Navigation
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
    ): DigestRunner {
        val facts = StoredFactSheet(sync, analysis, overview, policy, overrides, corporateCalendar, fundamentals)
        return DigestRunner(
            clock = clock,
            store = store,
            calendar = calendar,
            build = { at -> facts.build(at).withCandidateBuyContexts(ideas?.candidateBuyContexts(at).orEmpty()) },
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
        )
    }

    @Bean
    fun dailyDigestRenderer() = DailyDigestRenderer()

    @Bean
    fun digestCommand(sender: DigestSender, runner: DigestRunner, properties: DailyDigestProperties) = DigestCommand(
        destination = sender.destination,
        testPreview = if (properties.testEnabled) runner::testPreview else null,
        fresh = if (properties.researchEnabled) runner::fresh else null,
        run = runner::manual,
    )

    @Bean(destroyMethod = "close")
    fun dailyDigestJob(runner: DigestRunner, properties: DailyDigestProperties, clock: Clock) =
        ru.enzolu.invest.schedule.DailyDigestJob(runner, properties.automaticEnabled, clock)
}
