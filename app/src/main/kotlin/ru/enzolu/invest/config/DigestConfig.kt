package ru.enzolu.invest.config

import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckService
import ru.enzolu.invest.digest.analysis.FileInstrumentActionsSource
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.digest.policy.FilePolicySource
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.FileOverridesSource
import java.time.Clock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.render.MarketRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketBreadthRepository
import ru.enzolu.invest.domain.port.CommodityFutureRepository
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.ObservationHistory
import ru.enzolu.invest.digest.evaluation.RecommendationEvaluationReport

@Configuration(proxyBeanMethods = false)
class DigestConfig {
    @Bean
    fun portfolioSync(broker: BrokerPort, accounts: AccountRepository, instruments: InstrumentRepository,
        snapshots: PortfolioSnapshotRepository, operations: OperationRepository, clock: Clock) =
        PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)

    @Bean
    fun recommendationEvaluationReport(history: RecommendationHistory, instruments: InstrumentRepository,
        market: MarketStore, clock: Clock, shadowOrders: ru.enzolu.invest.domain.port.ShadowOrderRepository,
        observations: ObservationHistory, instrumentActions: InstrumentActionsSource) =
        RecommendationEvaluationReport(history, instruments, market.bars, clock, shadowOrders, observations, instrumentActions)

    @Bean
    fun portfolioRenderer() = PortfolioRenderer()

    @Bean
    fun marketStore(bars: MarketBarRepository, keyRates: KeyRateRepository, fxRates: FxRateRepository,
        gCurve: GCurveRepository, securityInfo: SecurityInfoRepository, bondSchedules: BondScheduleRepository,
        breadth: MarketBreadthRepository, commodities: CommodityFutureRepository) =
        MarketStore(bars, keyRates, fxRates, gCurve, securityInfo, bondSchedules, breadth, commodities)

    @Bean
    fun marketDataSync(moex: MoexPort, cbr: CbrPort, store: MarketStore, accounts: AccountRepository,
        snapshots: PortfolioSnapshotRepository, instruments: InstrumentRepository, clock: Clock, operations: OperationRepository,
        history: ru.enzolu.invest.domain.port.RecommendationHistory) =
        MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock, operations, history)

    @Bean
    fun policySource(properties: PolicyProperties): PolicySource = FilePolicySource(properties.path)

    @Bean
    fun overridesSource(properties: PolicyProperties): OverridesSource = FileOverridesSource(properties.overridesPath)

    @Bean
    fun instrumentActions(properties: PolicyProperties): InstrumentActionsSource =
        FileInstrumentActionsSource(properties.overridesPath.resolveSibling("instrument-actions.yaml"))

    @Bean
    fun portfolioAnalysis(store: MarketStore, operations: OperationRepository, snapshots: PortfolioSnapshotRepository,
        instruments: InstrumentRepository, clock: Clock, policySource: PolicySource, overridesSource: OverridesSource,
        ratings: ru.enzolu.invest.domain.port.IssueRatingRepository, instrumentActions: InstrumentActionsSource) =
        PortfolioAnalysis(store, operations, snapshots, instruments, clock, policySource, overridesSource, ratings, instrumentActions)

    @Bean
    fun marketOverview(store: MarketStore, clock: Clock) = MarketOverview(store, clock)

    @Bean
    fun portfolioReport(renderer: PortfolioRenderer) = PortfolioReport(renderer)

    @Bean
    fun marketRenderer() = MarketRenderer()

    @Bean
    fun checkRenderer() = CheckRenderer()

    @Bean
    fun checkService(broker: BrokerPort, sync: PortfolioSync, marketSync: MarketDataSync,
        analysis: PortfolioAnalysis, policySource: PolicySource, overridesSource: OverridesSource,
        store: MarketStore, clock: Clock, ratings: ru.enzolu.invest.digest.collect.IssueRatingSync?) =
        CheckService(broker, sync, marketSync, analysis, policySource, overridesSource, store, clock, ratings)
}
