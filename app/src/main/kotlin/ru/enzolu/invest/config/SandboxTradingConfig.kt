package ru.enzolu.invest.config

import io.grpc.ManagedChannel
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.analytics.evaluation.ShadowOrderExecutor
import ru.enzolu.invest.broker.tinvest.TinvestChannels
import ru.enzolu.invest.broker.tinvest.TinvestSandboxTrading
import ru.enzolu.invest.broker.tinvest.TinvestSandboxAccountReader
import ru.enzolu.invest.broker.tinvest.TinvestSandboxPortfolioReader
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.enzolu.invest.domain.port.SandboxAccountReader
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.RecommendationHistory
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import java.time.Clock
import ru.enzolu.invest.schedule.SandboxAutomaticTradingJob

/** Explicit sandbox-only write channel. It is absent unless the owner opts in. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["invest.tinvest.sandbox-enabled"], havingValue = "true")
class SandboxTradingConfig {
    @Bean(destroyMethod = "shutdownNow")
    fun tinvestSandboxChannel(properties: TinvestProperties): ManagedChannel =
        TinvestChannels.create(properties.sandboxTarget, properties.sandboxToken, appName = "enzolu.invest.sandbox")

    @Bean
    fun sandboxTrading(@Qualifier("tinvestSandboxChannel") tinvestSandboxChannel: ManagedChannel): SandboxTradingPort =
        TinvestSandboxTrading(tinvestSandboxChannel)

    @Bean
    fun sandboxAccountReader(@Qualifier("tinvestSandboxChannel") tinvestSandboxChannel: ManagedChannel): SandboxAccountReader =
        TinvestSandboxAccountReader(tinvestSandboxChannel)

    @Bean
    fun sandboxPortfolioReader(
        @Qualifier("tinvestSandboxChannel") tinvestSandboxChannel: ManagedChannel,
        clock: Clock,
    ): SandboxPortfolioReader = TinvestSandboxPortfolioReader(tinvestSandboxChannel, clock)

    @Bean
    fun shadowOrderExecutor(
        trading: SandboxTradingPort,
        orders: ShadowOrderRepository,
        clock: Clock,
    ) = ShadowOrderExecutor(trading, enabled = true, orders = orders, clock = clock)

    @Bean
    fun shadowOrderService(
        accounts: AccountRepository,
        history: RecommendationHistory,
        orders: ShadowOrderRepository,
        executor: ShadowOrderExecutor,
        sandboxAccounts: SandboxAccountReader,
        clock: Clock,
    ) = ShadowOrderService(accounts, history, orders, executor, clock, sandboxAccounts)

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = ["invest.tinvest.sandbox-automatic-enabled"], havingValue = "true")
    fun sandboxAutomaticTradingJob(service: ShadowOrderService, clock: Clock, status: OperationalStatusRegistry) =
        SandboxAutomaticTradingJob(true, service::automatic, clock, status = status)
}
