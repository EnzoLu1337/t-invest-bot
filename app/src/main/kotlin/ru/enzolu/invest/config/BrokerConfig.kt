package ru.enzolu.invest.config

import io.grpc.ManagedChannel
import java.time.Clock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.broker.tinvest.TinvestBonds
import ru.enzolu.invest.broker.tinvest.TinvestBroker
import ru.enzolu.invest.broker.tinvest.TinvestChannels
import ru.enzolu.invest.broker.tinvest.TinvestConsensus
import ru.enzolu.invest.broker.tinvest.TinvestFundamentals
import ru.enzolu.invest.broker.tinvest.TinvestFunds
import ru.enzolu.invest.domain.port.BrokerPort

@Configuration(proxyBeanMethods = false)
class BrokerConfig {

    @Bean
    fun clock(): Clock = Clock.systemUTC()

    /** Connects lazily on the first call; fails fast here only when the token is missing. */
    @Bean(destroyMethod = "shutdownNow")
    fun tinvestChannel(properties: TinvestProperties): ManagedChannel =
        TinvestChannels.create(properties.target, properties.token)

    @Bean
    fun fundamentalsSource(tinvestChannel: ManagedChannel): TinvestFundamentals = TinvestFundamentals(tinvestChannel)

    @Bean
    fun consensusSource(tinvestChannel: ManagedChannel) = TinvestConsensus(tinvestChannel)

    @Bean
    fun fundCatalogue(tinvestChannel: ManagedChannel) = TinvestFunds(tinvestChannel)

    @Bean
    fun bondCatalogue(tinvestChannel: ManagedChannel, clock: Clock) = TinvestBonds(tinvestChannel, clock)

    @Bean
    fun broker(tinvestChannel: ManagedChannel, clock: Clock): BrokerPort = TinvestBroker(tinvestChannel, clock)
}
