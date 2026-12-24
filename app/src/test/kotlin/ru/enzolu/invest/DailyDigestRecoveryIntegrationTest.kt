package ru.enzolu.invest

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.nio.file.Path
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import ru.enzolu.invest.config.OperationalStatusRegistry
import ru.enzolu.invest.config.OperationalStatusService
import ru.enzolu.invest.digest.run.DigestRunner
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestArchive
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRunKind
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.SendOutcome
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.DigestSender
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(properties = [
    "invest.tinvest.token=test-token",
    "invest.telegram.enabled=true",
    "invest.telegram.bot-token=123456:test-token",
    "invest.telegram.chat-id=1001",
    "invest.telegram.base-url=http://127.0.0.1:9",
    "invest.market.sync-on-startup=false",
    "invest.schedule.collection-cron=-",
    "invest.digest.automatic-enabled=true",
    "invest.digest.omniroute.enabled=false",
])
@Import(PostgresTestcontainer::class, DailyDigestRecoveryIntegrationTest.Fakes::class)
class DailyDigestRecoveryIntegrationTest @Autowired constructor(
    private val runner: DigestRunner,
    private val store: DigestRunStore,
    private val jdbc: JdbcClient,
    private val sender: RecoverySender,
    private val status: OperationalStatusService,
    private val registry: OperationalStatusRegistry,
    @Value("\${invest.digest.automatic-enabled}") private val automaticEnabled: Boolean,
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {
        @Bean @Primary fun fakeClock(): Clock = Clock.fixed(Instant.parse("2026-12-08T16:15:00Z"), MOSCOW)
        @Bean @Primary fun fakeSender(): RecoverySender = RecoverySender()
        @Bean @Primary fun calendar(): TradingCalendar = TradingCalendar { MarketSession.Unknown }
    }

    @Test
    fun `automatic delivery without collection warns even after a successful market sync`() {
        registry.success("market-sync")
        val sync = status.read().synchronization
        sync.state shouldBe "SUCCESS"
        sync.warnings shouldContain "Автосводка включена, но сбор портфеля и рынка по расписанию отключён"
    }

    @Test
    fun `inflight part becomes unknown on recovery and changed recipient never receives it`() {
        val runId = withDateEventually(TEST_DATE) { locked ->
            val run = locked.start(DigestRunKind.MANUAL, DigestRole.PREVIEW, TEST_NOW, "c".repeat(64))
            locked.rendered(run.id, archive(), listOf("persisted exact html"))
            locked.beginPart(run.id, 1, TEST_NOW.plusSeconds(1))
            run.id
        }

        automaticEnabled shouldBe true
        runner.recover()
        runner.recover()
        jdbc.sql("select status from digest_run where id = :id").param("id", runId)
            .query(String::class.java).single() shouldBe "DELIVERY_UNKNOWN"
        jdbc.sql("select status from digest_message_part where run_id = :id").param("id", runId)
            .query(String::class.java).single() shouldBe "UNKNOWN"
        sender.sent shouldBe emptyList()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun policyFiles(registry: DynamicPropertyRegistry) {
            val loader = Thread.currentThread().contextClassLoader
            registry.add("invest.policy.path") {
                Path.of(requireNotNull(loader.getResource("policy.yaml")).toURI()).toString()
            }
            registry.add("invest.policy.overrides-path") {
                Path.of(requireNotNull(loader.getResource("instrument-overrides.yaml")).toURI()).toString()
            }
        }

        val TEST_DATE = LocalDate.parse("2026-12-08")
        val TEST_NOW = Instant.parse("2026-12-08T16:15:00Z")
    }

    private fun <T : Any> withDateEventually(date: LocalDate, block: (ru.enzolu.invest.domain.port.LockedDigestDate) -> T): T {
        repeat(100) {
            store.tryWithDate(date, block)?.let { return it }
            Thread.sleep(25)
        }
        error("Digest date lock was not released")
    }

    private fun archive() = DigestArchive(
        FactSheet(TEST_DATE, TEST_NOW, emptyList(), emptyList(), emptyList(), emptySet(), emptyList(), null, false),
        null, Commentary.Absent(NoCommentary.DISABLED),
    )

    class RecoverySender : DigestSender {
        override val destination = "d".repeat(64)
        val sent = mutableListOf<String>()
        override fun send(html: String, finalPart: Boolean): SendOutcome {
            sent += html
            return SendOutcome.Accepted(99)
        }
    }

}
