package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.jupiter.api.Test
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
) {
    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {
        @Bean @Primary fun clockForRatings(): Clock = Clock.fixed(now, MOSCOW)
        @Bean @Primary fun source() = FakeSource()
    }

    class FakeSource : IssueRatingSource {
        val calls = CopyOnWriteArrayList<String>()
        var confirmations = 0
        override fun confirm(isin: String, row: IssueRating): Boolean {
            confirmations++
            return isin == "RU0000000011" && row.nkrSlug == "Example-RA-301026"
        }
        override fun search(isin: String, today: LocalDate): List<IssueRating> {
            calls += isin
            return listOf(IssueRating("НКР", "A+.ru", today, "TBND", "NW", "https://ratings.ru/ratings/press-releases/Example-RA-301026/"))
        }
    }

    @Test
    fun `enabled job collects once and a digest reads the stored result without network calls`() {
        val account = accounts.upsert(Account(null, "ratings-test", AccountKind.REAL, "Тест", true, BrokerAccountType.BROKERAGE))
        val uid = InstrumentUid("synthetic-bond")
        val amount = Money.of("1000", CurrencyCode.RUB)
        instruments.upsert(Instrument(uid, "figi", "TEST", "TQCB", "RU0000000011", InstrumentType.BOND, "Тест",
            null, 1, CurrencyCode.RUB, amount, emptySet(), null, now))
        snapshots.save(PortfolioSnapshot(account.id!!, LocalDate.parse("2026-10-30"), now, amount, Money.zero(CurrencyCode.RUB),
            listOf(Position(uid, BigDecimal.ONE, amount, amount, amount, null, null))))
        job.refreshStored()
        job.refreshStored()
        val input = StoredFactSheet(portfolio, analysis, market, policy, overrides).build(now)
        val text = DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
        text.joinToString("\n") shouldContain "RU0000000011 · НКР · A+.ru · 30.10.2026"
        input.analyses.values.single().profiles.getValue(uid).rating?.value?.rating?.grade shouldBe "A+"
        text.joinToString("\n") shouldContain "подтверждено НКР"
        status.read().ratings!!.detail!! shouldContain "подтверждено агентством · 1"
        val web = ru.enzolu.invest.config.WebAppConfig().webStatusSource(status).read()
        web.ratings!!.detail!! shouldContain "подтверждено агентством · 1"
        source.confirmations shouldBe 1
        source.calls.toList() shouldBe listOf("RU0000000011")
    }

    companion object { private val now = Instant.parse("2026-10-30T16:15:00Z") }
}
