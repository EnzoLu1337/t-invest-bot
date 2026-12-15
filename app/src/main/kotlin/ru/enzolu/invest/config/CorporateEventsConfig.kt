package ru.enzolu.invest.config

import io.grpc.ManagedChannel
import java.time.Clock
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import ru.enzolu.invest.broker.tinvest.TinvestCorporateEvents
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource
import ru.enzolu.invest.digest.collect.CorporateEventsSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.corporate.CorporateUniverse
import ru.enzolu.invest.digest.render.CorporateRenderer
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.port.CorporateEventsSource
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.schedule.CorporateEventsJob
import ru.enzolu.invest.telegram.CorporateCommand

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = ["invest.corporate-events.enabled"], havingValue = "true")
class CorporateEventsConfig {
    @Bean
    fun corporateEventsSource(channel: ManagedChannel): CorporateEventsSource = TinvestCorporateEvents(channel)

    @Bean
    fun corporateUniverse(snapshots: PortfolioSnapshotRepository, operations: OperationRepository,
        instruments: InstrumentRepository) = CorporateUniverse(snapshots, operations, instruments)

    @Bean
    fun corporateCalendar(universe: CorporateUniverse, repository: CorporateEventsRepository,
        bondSchedules: BondScheduleRepository, instrumentActions: InstrumentActionsSource) =
        CorporateCalendar(universe, repository, bondSchedules, instrumentActions)

    @Bean
    fun corporateEventsSync(portfolio: PortfolioSync, universe: CorporateUniverse, source: CorporateEventsSource,
        repository: CorporateEventsRepository, clock: Clock) = CorporateEventsSync(portfolio, universe, source, repository, clock)

    // The job owns shutdown. Keep this explicit: Boot's schedulers must not use this worker.
    @Bean(destroyMethod = "", defaultCandidate = false)
    fun corporateEventsWorker(): ExecutorService =
        Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("corporate-events").factory())

    @Bean
    fun corporateEventsJob(sync: CorporateEventsSync, @Qualifier("corporateEventsWorker") worker: ExecutorService) =
        CorporateEventsJob(sync::refresh, worker)

    @Bean
    @ConditionalOnBooleanProperty(name = ["invest.telegram.enabled"], matchIfMissing = true)
    fun corporateCommand(calendar: CorporateCalendar, sync: PortfolioSync, clock: Clock): CorporateCommand {
        val renderer = CorporateRenderer()
        return CorporateCommand { page ->
            val asOf = clock.instant()
            val stored = sync.storedAccounts()
            val view = if (page == CalendarPage.INCOME) calendar.readIncome(stored, asOf) else calendar.read(stored, asOf)
            renderer.render(page, view)
        }
    }
}
