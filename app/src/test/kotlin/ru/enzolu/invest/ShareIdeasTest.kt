package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.digest.analysis.PolicyView
import ru.enzolu.invest.digest.analysis.ShareScreener
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.digest.policy.FilePolicySource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.InstrumentOverride
import ru.enzolu.invest.analytics.policy.Holding
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.ProfileField
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.digest.render.ShareIdeas
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.ShareMetric
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class ShareIdeasTest {
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private val cash = Money.of("100", CurrencyCode.RUB)
    private val account = Account(1, "private", AccountKind.REAL, "private", true, BrokerAccountType.IIS)
    private val snapshot = PortfolioSnapshot(1, LocalDate.parse("2026-12-17"), now, cash, cash, emptyList())
    private var sync = AccountSync(account, snapshot, ConsistencyReport(emptyList(), true), emptyMap(), 0)
    private val policy = (FilePolicySource(Path.of(requireNotNull(javaClass.getResource("/policy.yaml")).toURI()))
        .load() as PolicyLoad.Loaded).policy
    private var view = PolicyView(PolicyLoad.Loaded(policy), emptyList(), emptyList(), emptyMap(), null,
        null, emptyList(), state = PortfolioState(emptyList(), cash.amount))
    private var stored: ShareScreen? = null
    private val repo = object : ShareScreens {
        override fun find(week: LocalDate) = stored?.takeIf { it.week == week }
        override fun save(screen: ShareScreen): Boolean {
            check(stored == null)
            stored = screen
            return true
        }
    }
    private var requests = 0
    private var fail = false
    private var overrides = OverridesLoad.Loaded(emptyMap())
    private val watched = mutableListOf<Watched>()
    private val jobs = mutableListOf<Runnable>()
    private val service = ShareIdeas({ listOf(StoredAccount(account, sync)) }, { watched }, { view }, repo,
        ShareScreener({ requests++; check(!fail) { "private-error" }; setOf("ABC", "DEF", "GHI") }, { codes ->
            codes.mapIndexed { i, code -> ShareMetric(InstrumentUid(code), code, code, "financial", false,
                (i+1).toBigDecimal(), 5.toBigDecimal(), null, null) }
        }, { code -> SecurityInfo(code, "issuer", null, null, false, false, now, qualifiedOnly = false) },
        { code, _, end -> generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
            .take(20).map { DailyBar(code, "TQBR", it, 1.toBigDecimal(), QuoteUnit.CURRENCY, 50000000.toBigDecimal()) }.toList()
        }, { InstrumentActions(emptyList()) }), Clock.fixed(now, ZoneOffset.UTC), { jobs.add(it) }, { overrides })

    @Test fun `only explicit refresh schedules work and weekly list is rechecked on read`() {
        service.report(false) shouldContain "нет отбора"
        jobs.size shouldBe 0
        repeat(2) { service.report(true) shouldContain "Отбор запущен" }
        jobs.single().run()
        val text = service.report(true)
        text shouldContain "ABC"
        text shouldContain "Черновик"
        text shouldContain "P/E"
        text shouldNotContain "private"
        watched.add(Watched(InstrumentUid("ABC"), "ABC", "TQBR", null))
        service.report(false) shouldNotContain "ABC"
        watched.clear()
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(exclude = setOf("ABC")))))
        service.report(false) shouldNotContain "ABC"
        requests shouldBe 1
        jobs.size shouldBe 1
    }

    @Test fun `incomplete stale or unvalued snapshots never schedule market work`() {
        sync = sync.copy(snapshot = snapshot.copy(cashObserved = false))
        service.report(true) shouldContain "сним"
        sync = sync.copy(snapshot = snapshot.copy(takenAt = now.minusSeconds(864000)))
        service.report(true) shouldContain "сним"
        sync = sync.copy(snapshot = snapshot)
        view = view.copy(unvalued = listOf(InstrumentUid("missing")))
        service.report(true) shouldContain "сним"
        jobs.size shouldBe 0
    }

    @Test fun `failed index response has no candidates and backs off`() {
        fail = true
        service.report(true)
        jobs.single().run()
        val failure = service.report(true)
        failure shouldContain "через час"
        failure shouldNotContain "private-error"
        jobs.size shouldBe 1
        stored shouldBe null
    }

    @Test fun `existing hard issuer exposure and override grouping apply to cached picks`() {
        service.report(true)
        jobs.single().run()
        val uid = InstrumentUid("existing")
        val profile = InstrumentProfile(uid, ProfileField("group", ProfileSource.OVERRIDE, now), true, "other",
            emptySet(), null, false, false, false, null, null, null)
        val holding = Holding(uid, InstrumentType.SHARE, 1.toBigDecimal(), 20.toBigDecimal(), profile)
        view = view.copy(state = PortfolioState(listOf(holding), 80.toBigDecimal()))
        service.report(false) shouldContain "ABC"
        overrides = OverridesLoad.Loaded(mapOf("ABC" to InstrumentOverride("ABC", "group", setOf(FactorTag.BANKS), null, null)))
        service.report(false) shouldNotContain "ABC"
    }
}
