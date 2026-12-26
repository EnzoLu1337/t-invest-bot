package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.OperationalStatusRegistry
import ru.enzolu.invest.config.OperationalStatusService
import ru.enzolu.invest.config.OmniRouteProperties
import ru.enzolu.invest.config.TinvestProperties
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.config.renderTelegram
import ru.enzolu.invest.config.toWeb
import ru.enzolu.invest.digest.collect.IssueRatingSync
import ru.enzolu.invest.domain.market.RatingCheck
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.facts.StoredFactSheet
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.portfolio.*
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.schedule.IssueRatingJob
import ru.enzolu.invest.storage.PostgresTestcontainer

@SpringBootTest(properties = [
    "invest.tinvest.token=test-token", "invest.telegram.enabled=false", "invest.market.sync-on-startup=false",
    "invest.schedule.collection-cron=-", "invest.ratings.enabled=true", "invest.ratings.cron=-",
    "invest.digest.automatic-enabled=false", "invest.digest.omniroute.enabled=false",
])
@Import(PostgresTestcontainer::class, IssueRatingIntegrationTest.Fakes::class)
@Transactional
class IssueRatingIntegrationTest @Autowired constructor(
    private val accounts: AccountRepository, private val instruments: InstrumentRepository,
    private val snapshots: PortfolioSnapshotRepository, private val portfolio: PortfolioSync,
    private val analysis: PortfolioAnalysis, private val market: MarketOverview,
    private val policy: PolicySource, private val overrides: OverridesSource,
    private val status: ru.enzolu.invest.config.OperationalStatusService,
    private val job: IssueRatingJob, private val source: FakeSource,
    private val repository: IssueRatingRepository, private val sync: IssueRatingSync,
    private val registry: OperationalStatusRegistry,
    private val marketStore: MarketStore, private val issue: LastIssue, private val ledger: LlmLedger,
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {
        @Bean @Primary fun clockForRatings(): Clock = Clock.fixed(now, MOSCOW)
        @Bean @Primary fun source() = FakeSource()
    }

    class FakeSource : IssueRatingSource {
        val calls = CopyOnWriteArrayList<String>()
        var confirmations = 0
        var failure: RatingStage? = null
        var empty = false
        override fun confirm(isin: String, row: IssueRating): Boolean {
            confirmations++
            return isin == "RU0000000011" && row.nkrSlug == "Example-RA-301026"
        }
        override fun search(isin: String, today: LocalDate): List<IssueRating> {
            calls += isin
            failure?.let { throw RatingLookupException(it) }
            if (empty) return emptyList()
            return listOf(IssueRating("НКР", "A+.ru", today, "TBND", "NW", "https://ratings.ru/ratings/press-releases/Example-RA-301026/"))
        }
    }

    @BeforeEach
    fun reset() {
        source.calls.clear()
        source.confirmations = 0
        source.failure = null
        source.empty = false
        registry.disabled("ratings")
    }

    private fun holdings(isins: List<String> = listOf("RU0000000011")) {
        val account = accounts.upsert(Account(null, "ratings-test", AccountKind.REAL, "Тест", true, BrokerAccountType.BROKERAGE))
        val amount = Money.of("1000", CurrencyCode.RUB)
        val positions = isins.mapIndexed { index, isin ->
            val uid = InstrumentUid("synthetic-bond-$index")
            instruments.upsert(Instrument(uid, "figi-$index", "TEST$index", "TQCB", isin, InstrumentType.BOND, "Тест",
                null, 1, CurrencyCode.RUB, amount, emptySet(), null, now))
            Position(uid, BigDecimal.ONE, amount, amount, amount, null, null)
        }
        // The snapshot upsert flushes and clears the persistence context before the read.
        snapshots.save(PortfolioSnapshot(account.id!!, LocalDate.parse("2026-10-30"), now, amount * isins.size.toBigDecimal(),
            Money.zero(CurrencyCode.RUB), positions))
    }

    @Test
    fun `disabled checks do not turn historical failures into a warning`() {
        holdings()
        repository.append(RatingCheck("RU0000000011", now, null))
        val disabled = OperationalStatusService(portfolio, marketStore, { null }, issue, ledger, registry,
            Clock.fixed(now, MOSCOW), false, OmniRouteProperties(), TinvestProperties(), false)
        disabled.read().ratings?.state shouldBe "DISABLED"
        source.calls.size shouldBe 0
    }

    @Test
    fun `legacy failed searches remain visible without inventing a registry reason`() {
        holdings()
        repository.append(RatingCheck("RU0000000011", now, null))
        val summary = status.read()
        val report = requireNotNull(summary.ratings)
        report.state shouldBe "INCOMPLETE"
        report.detail!! shouldContain "причина ошибки не сохранена"
        report.detail shouldContain "Запросы сегодня · 1/1"
        report.detail shouldContain "Успешных поисков в реестре · 0"
        val warning = summary.warnings.single { it.startsWith("Рейтинги") }
        warning shouldContain "причина ошибки не сохранена"
        warning shouldContain "с 31.10.2026 МСК"
        warning shouldContain "ratings.cbr.ru"
        warning.contains("Последняя попытка") shouldBe false
        summary.renderTelegram() shouldContain warning
        summary.toWeb().warnings shouldBe summary.warnings
        job.refreshStored() shouldBe 0
        source.calls.size shouldBe 0
    }

    @Test
    fun `the next Moscow day replaces a legacy error once and shares the daily gate with candidate checks`() {
        val isin = "RU0000000011"
        holdings(listOf(isin))
        repository.append(RatingCheck(isin, now, null))
        val held = portfolio.latestStored()
        val bond = held.single().instruments.getValue(InstrumentUid("synthetic-bond-0"))
        val midnight = Instant.parse("2026-10-30T21:00:00Z")
        fun reopened(at: Instant) = IssueRatingSync(source, repository, Clock.fixed(at, MOSCOW))
        source.failure = RatingStage.REGISTRY_ERROR
        val before = reopened(midnight.minusSeconds(1))
        before.refreshCandidate(bond)
        before.refresh(held) shouldBe emptyMap()
        source.calls.size shouldBe 0
        reopened(midnight).refresh(held) shouldBe mapOf(RatingStage.REGISTRY_ERROR to 1)
        val sameDay = reopened(midnight.plusSeconds(5))
        sameDay.refreshCandidate(bond)
        sameDay.refresh(held) shouldBe emptyMap()
        val coverage = sameDay.coverage(held, midnight.plusSeconds(5))
        coverage.unknownErrors shouldBe 0
        coverage.stages shouldBe mapOf(RatingStage.REGISTRY_ERROR to 1)
        coverage.lastAttempt shouldBe midnight
        source.calls.toList() shouldBe listOf(isin)
        source.confirmations shouldBe 0
        repository.latest(setOf(isin), now)[isin] shouldBe RatingCheck(isin, now, null)
    }

    @Test
    fun `a restart after registry failure keeps the warning and prior search without retrying`() {
        holdings()
        val previousSuccess = now.minusSeconds(86400)
        repository.append(RatingCheck("RU0000000011", previousSuccess, emptyList()))
        source.failure = RatingStage.REGISTRY_ERROR
        job.refreshStored() shouldBe 1
        registry.disabled("ratings")
        val fresh = OperationalStatusRegistry(Clock.fixed(now, MOSCOW))
        val restarted = IssueRatingJob(fresh) { sync.refresh(portfolio.latestStored()) }
        try {
            restarted.refreshStored() shouldBe 0
            restarted.refreshStored() shouldBe 0
        } finally {
            restarted.destroy()
        }
        val afterRestart = OperationalStatusService(portfolio, marketStore, { null }, issue, ledger, fresh,
            Clock.fixed(now, MOSCOW), false, OmniRouteProperties(), TinvestProperties(), false, ratingSync = sync)
        val report = afterRestart.read()
        val ratings = requireNotNull(report.ratings)
        val coverage = requireNotNull(ratings.ratingCoverage)
        coverage.lastAttempt shouldBe now
        coverage.lastSuccess shouldBe previousSuccess
        coverage.checked shouldBe 1
        coverage.required shouldBe 1
        coverage.successful shouldBe 0
        coverage.confirmed shouldBe 0
        report.toWeb().ratings?.ratingCoverage shouldBe coverage
        ratings.state shouldBe "INCOMPLETE"
        ratings.detail!! shouldContain "реестр ЦБ вернул ошибку поиска · 1"
        ratings.detail shouldContain "29.10.2026 19:15"
        report.overall shouldBe "WARNING"
        val warning = report.warnings.single { it.startsWith("Рейтинги") }
        warning shouldContain "реестр ЦБ вернул ошибку поиска"
        warning shouldContain "с 31.10.2026 МСК"
        warning.contains("рейтинг не найден") shouldBe false
        report.renderTelegram() shouldContain ratings.detail
        report.toWeb().ratings?.detail shouldBe ratings.detail
        source.calls.size shouldBe 1
    }

    @Test
    fun `failed worker keeps the retry guidance for the issue that already failed today`() {
        holdings(listOf("RU0000000011", "RU0000000029"))
        repository.append(RatingCheck("RU0000000011", now, null, RatingStage.REGISTRY_ERROR))
        registry.failure("ratings", "Не удалось обновить рейтинги")

        val report = status.read()
        report.overall shouldBe "FAILED"
        report.ratings?.state shouldBe "FAILED"
        val warning = report.warnings.single { "реестр ЦБ вернул ошибку поиска" in it }
        warning shouldContain "Не удалось обновить рейтинги"
        warning shouldContain "Сегодня без запроса · 1"
        warning shouldContain "с 31.10.2026 МСК"
        warning shouldContain "ratings.cbr.ru"
        report.renderTelegram() shouldContain warning
        report.toWeb().warnings shouldBe report.warnings
        source.calls.size shouldBe 0
    }

    @Test
    fun `partial batches include unchecked holdings and completed empty searches are not failures`() {
        val isins = (1..11).map { i ->
            (0..9).map { "RU" + i.toString().padStart(9, '0') + it }.single { ru.enzolu.invest.domain.market.validIsin(it) }
        }
        holdings(isins)
        source.empty = true
        status.read().ratings?.state shouldBe "INCOMPLETE"
        source.calls.size shouldBe 0
        job.refreshStored()
        source.calls.size shouldBe 10
        val partial = requireNotNull(status.read().ratings)
        partial.state shouldBe "INCOMPLETE"
        partial.ratingCoverage?.missing shouldBe 1
        partial.ratingCoverage?.successful shouldBe 10
        partial.ratingCoverage?.confirmed shouldBe 0
        partial.detail!! shouldContain "10/11"
        partial.detail shouldContain "Сегодня без запроса · 1"
        partial.detail shouldContain "Без истории проверок · 1"
        status.read().warnings.none { "ratings.cbr.ru" in it } shouldBe true
        job.refreshStored()
        val complete = requireNotNull(status.read().ratings)
        complete.state shouldBe "SUCCESS"
        complete.ratingCoverage?.lastSuccess shouldBe now
        complete.ratingCoverage?.confirmed shouldBe 0
        complete.detail!! shouldContain "11/11"
        complete.detail shouldContain "рейтинг не найден · 11"
        source.calls.size shouldBe 11
    }

    @Test
    fun `an older failed check is pending today without deferring it to tomorrow`() {
        holdings()
        repository.append(RatingCheck("RU0000000011", now.minusSeconds(86400), null, RatingStage.REGISTRY_ERROR))
        val report = status.read()
        val ratings = requireNotNull(report.ratings)
        ratings.state shouldBe "INCOMPLETE"
        ratings.detail!! shouldContain "Сегодня без запроса · 1"
        ratings.detail.contains("Без истории проверок") shouldBe false
        ratings.detail shouldContain "реестр ЦБ вернул ошибку поиска"
        val warning = report.warnings.single { it.startsWith("Рейтинги") }
        warning shouldContain "Сегодня без запроса · 1"
        warning.contains("31.10.2026") shouldBe false
        source.calls.size shouldBe 0
    }

    @Test
    fun `registry success time is distinct from the age of retained agency proof`() {
        holdings()
        val previous = now.minusSeconds(8 * 86400)
        val evidence = IssueRating("НКР", "A+.ru", LocalDate.parse("2026-07-13"), "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-130726/", previous)
        repository.append(RatingCheck("RU0000000011", now, listOf(evidence), RatingStage.CONFIRMED))
        val coverage = requireNotNull(status.read().ratings?.ratingCoverage)
        coverage.lastSuccess shouldBe now
        coverage.confirmed shouldBe 1
        coverage.oldestProofAgeSeconds shouldBe 8 * 86400L
        source.calls.size shouldBe 0
    }

    @Test
    fun `enabled job collects once and a digest reads the stored result without network calls`() {
        holdings()
        val uid = InstrumentUid("synthetic-bond-0")
        job.refreshStored()
        job.refreshStored()
        val input = StoredFactSheet(portfolio, analysis, market, policy, overrides).build(now)
        val text = DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
        text.joinToString("\n") shouldContain "RU0000000011 · НКР · A+.ru · 30.10.2026"
        input.analyses.values.single().profiles.getValue(uid).rating?.value?.rating?.grade shouldBe "A+"
        text.joinToString("\n") shouldContain "подтверждено НКР"
        val diagnostic = requireNotNull(status.read().ratings)
        diagnostic.detail!! shouldContain "подтверждено агентством · 1"
        diagnostic.ratingCoverage?.confirmed shouldBe 1
        diagnostic.ratingCoverage?.oldestProofAgeSeconds shouldBe 0L
        val web = ru.enzolu.invest.config.WebAppConfig().webStatusSource(status).read()
        web.ratings!!.detail!! shouldContain "подтверждено агентством · 1"
        source.confirmations shouldBe 1
        source.calls.toList() shouldBe listOf("RU0000000011")
    }

    companion object { private val now = Instant.parse("2026-10-30T16:15:00Z") }
}
