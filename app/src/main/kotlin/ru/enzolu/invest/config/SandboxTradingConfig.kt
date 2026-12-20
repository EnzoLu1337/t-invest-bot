package ru.enzolu.invest.config

import io.grpc.ManagedChannel
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.broker.tinvest.TinvestChannels
import ru.enzolu.invest.broker.tinvest.TinvestSandboxTrading
import ru.enzolu.invest.domain.port.SandboxTradingPort

/** Explicit sandbox-only write channel. It is absent unless the owner opts in. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["invest.tinvest.sandbox-enabled"], havingValue = "true")
class SandboxTradingConfig {
    @Bean(destroyMethod = "shutdownNow")
    fun tinvestSandboxChannel(properties: TinvestProperties): ManagedChannel =
        TinvestChannels.create(properties.sandboxTarget, properties.sandboxToken, appName = "enzolu.invest.sandbox")

    @Bean
    fun sandboxTrading(tinvestSandboxChannel: ManagedChannel): SandboxTradingPort =
        TinvestSandboxTrading(tinvestSandboxChannel)
}
