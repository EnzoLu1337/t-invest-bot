package ru.enzolu.invest.config

import java.time.Clock
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository

@Configuration(proxyBeanMethods = false)
class DigestConfig {
    @Bean
    fun portfolioSync(broker: BrokerPort, accounts: AccountRepository, instruments: InstrumentRepository,
        snapshots: PortfolioSnapshotRepository, operations: OperationRepository, clock: Clock) =
        PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)

    @Bean
    fun portfolioRenderer() = PortfolioRenderer()
}
