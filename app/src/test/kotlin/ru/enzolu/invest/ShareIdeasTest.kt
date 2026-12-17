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
import ru.enzolu.invest.digest.analysis.BondScreener
import ru.enzolu.invest.digest.analysis.FundScreener
import ru.enzolu.invest.domain.port.FundListing
import ru.enzolu.invest.domain.port.FundScreen
import ru.enzolu.invest.domain.port.FundScreens
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.BondListing
import ru.enzolu.invest.domain.port.BondClose
import ru.enzolu.invest.domain.port.BondScreen
import ru.enzolu.invest.domain.port.BondScreens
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
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private var bonds: BondScreen? = null
    private var maturity = 60L
    private var boards = 0
    private val issue = Instrument(InstrumentUid("new"), "", "SU26212RMFS9", "TQOB", "RU000A0JTK38",
        InstrumentType.BOND, "test", "government", 1, CurrencyCode.RUB, cash, emptySet(), null, now)
    private val bondRepo = object : BondScreens {
        override fun find(week: LocalDate) = bonds?.takeIf { it.week == week }
        override fun save(screen: BondScreen): Boolean {
            check(bonds == null)
            bonds = screen
            return true
        }
    }
    private var grade: String? = "A-.ru"
    private fun screener(corporate: Boolean): BondScreener {
        val listing = if (corporate) issue.copy(classCode = "TQCB", ticker = "RU0000000011",
            isin = "RU0000000011", sector = "energy") else issue
        return BondScreener({ listOf(BondListing(listing, true)) }, { board, date ->
            board shouldBe listing.classCode
            boards++
            listOf(BondClose(listing.ticker, date.plusYears(3), 15.toBigDecimal(), 730, 5000000.toBigDecimal()))
        }, { date -> listOf(1, 3).map { GCurvePoint(date, it.toBigDecimal(), 14.toBigDecimal()) } },
            { SecurityInfo(it.ticker, "1228", null, null, false, false, now, if (corporate) "exchange_bond" else "ofz_bond", qualifiedOnly = false) },
            { item, _, end -> generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
                .take(20).map { DailyBar(item.ticker, item.classCode, it, 100.toBigDecimal(), QuoteUnit.PERCENT_OF_NOMINAL,
                    5000000.toBigDecimal(), null, 15.toBigDecimal(), 730) }.toList()
            }, if (corporate) { _ -> Unit } else null, { isin ->
                grade?.let { RatingCheck(isin, now, listOf(IssueRating("НКР", it, snapshot.tradingDate, "TBND", "NW",
                    "https://ratings.ru/ratings/press-releases/issue/", now))) }
            }, clock)
    }
    private var funds: FundScreen? = null
    private var fundRequests = 0
    private val fundRepo = object : FundScreens {
        override fun find(week: LocalDate) = funds?.takeIf { it.week == week }
        override fun save(screen: FundScreen): Boolean {
            check(funds == null)
            funds = screen
            return true
        }
    }
    private val fundScreen = FundScreener({
        fundRequests++
        (1..6).map { FundListing(InstrumentUid("f$it"), "FUND$it", "isin$it", "Test <fund>", null, null,
            it == 1, it != 2, null) }
    }, { ticker, _ -> SecurityInfo(ticker, "issuer", null, null, false, false, now,
        "exchange_ppif", qualifiedOnly = false) }, { code, _, end ->
        generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
            .take(20).map { DailyBar(code, "TQBR", it, 1.toBigDecimal(), QuoteUnit.CURRENCY, 50000000.toBigDecimal()) }.toList()
    })
    private val service = service(screener(false))
    private fun service(bondScreen: BondScreener) = ShareIdeas({ listOf(StoredAccount(account, sync)) }, { watched }, { view }, repo,
        ShareScreener({ requests++; check(!fail) { "private-error" }; setOf("ABC", "DEF", "GHI") }, { codes ->
            codes.mapIndexed { i, code -> ShareMetric(InstrumentUid(code), code, code, "financial", false,
                (i+1).toBigDecimal(), 5.toBigDecimal(), null, null) }
        }, { code -> SecurityInfo(code, "issuer", null, null, false, false, now, qualifiedOnly = false) },
        { code, _, end -> generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
            .take(20).map { DailyBar(code, "TQBR", it, 1.toBigDecimal(), QuoteUnit.CURRENCY, 50000000.toBigDecimal()) }.toList()
        }, { InstrumentActions(emptyList()) }), clock, { jobs.add(it) }, { overrides },
        bondRepo, bondScreen, { codes -> codes.map { code ->
            BondSchedule(code, CurrencyCode.RUB, emptyList(), listOf(Amortization(
                snapshot.tradingDate.plusDays(maturity), 100.toBigDecimal(), true)), emptyList(), now)
        } }, fundRepo, fundScreen)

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

    @Test fun `one weekly budget for shares and bonds and no ratings traffic when disabled`() {
        service.report(true)
        jobs.single().run()
        val reply = service.report(false)
        reply shouldContain "ABC"
        reply shouldContain issue.ticker
        reply shouldContain "кривой"
        reply shouldContain "проверка рейтингов отключена"
        boards shouldBe 1
        watched.add(Watched(InstrumentUid("alias"), "other", "TQOB", issue.isin))
        service.report(false) shouldNotContain issue.ticker
        watched.clear()
        bonds = null
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(maxNewCandidatesPerWeek = 1))))
        service.report(true) shouldContain "лимит"
        jobs.size shouldBe 1
        boards shouldBe 1
    }

    @Test fun `replacement within sixty days triggers only bonds even at target allocation`() {
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(funds = false))))
        val existing = issue.copy(uid = InstrumentUid("old"), ticker = "OLD", isin = null)
        sync = sync.copy(instruments = mapOf(existing.uid to existing))
        val profile = InstrumentProfile(existing.uid, ProfileField("group", ProfileSource.OVERRIDE, now), true, "government",
            emptySet(), null, true, true, false, null, null, null)
        val holding = Holding(existing.uid, InstrumentType.BOND, 1.toBigDecimal(), 40.toBigDecimal(), profile)
        view = view.copy(state = PortfolioState(listOf(holding, holding.copy(uid = InstrumentUid("other"),
            type = InstrumentType.SHARE, valueRub = 50.toBigDecimal())), 10.toBigDecimal()))
        maturity = 61
        service.report(true)
        jobs.size shouldBe 0
        maturity = 60
        service.report(true) shouldContain "60 дней"
        jobs.single().run()
        requests shouldBe 0
        service.report(false) shouldContain issue.ticker
    }

    @Test fun `corporate rating and credit exposure are rechecked on every read`() {
        val ideas = service(screener(true))
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(bonds = setOf("corporate")))))
        ideas.report(true)
        jobs.single().run()
        ideas.report(false) shouldContain "рейтинг A-"
        grade = null
        ideas.report(false) shouldNotContain "RU0000000011"
        grade = "A-.ru"
        val uid = InstrumentUid("old")
        val profile = InstrumentProfile(uid, ProfileField("1228", ProfileSource.MOEX_ISS, now), true, "energy",
            emptySet(), null, true, false, false, null, null, null)
        val holding = Holding(uid, InstrumentType.BOND, 1.toBigDecimal(), 5.toBigDecimal(), profile)
        view = view.copy(state = PortfolioState(listOf(holding), 95.toBigDecimal()))
        ideas.report(false) shouldNotContain "RU0000000011"
        boards shouldBe 1
    }

    @Test fun `a confirmed issue below minimum does not enter weekly results`() {
        val ideas = service(screener(true))
        grade = "BBB+.ru"
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(bonds = setOf("corporate")))))
        ideas.report(true)
        jobs.single().run()
        requireNotNull(bonds).candidates.size shouldBe 0
    }

    @Test fun `funds use remaining slots after shares and bonds and recheck restrictions offline`() {
        service.report(false) shouldContain "Фонды"
        fundRequests shouldBe 0
        service.report(true)
        jobs.single().run()
        val reply = service.report(false)
        reply shouldContain "FUND3"
        reply shouldContain "Test &lt;fund&gt;"
        reply shouldNotContain "FUND1"
        reply shouldNotContain "FUND2"
        requireNotNull(funds).candidates.size shouldBe 3
        watched.add(Watched(InstrumentUid("old"), "OLD", "TQTF", "isin3"))
        service.report(false) shouldNotContain "FUND3"
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(funds = false))))
        service.report(true) shouldNotContain "FUND4"
        fundRequests shouldBe 1
        jobs.size shouldBe 1
    }

    @Test fun `existing screens already at cap prevent fund lookups even when shares are now watched`() {
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(funds = false))))
        service.report(true)
        jobs.single().run()
        watched.add(Watched(InstrumentUid("ABC"), "ABC", "TQBR", null))
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(maxNewCandidatesPerWeek = 2))))
        service.report(true) shouldContain "лимит"
        fundRequests shouldBe 0
        jobs.size shouldBe 1
    }

    @Test fun `fund need respects cash target and fund band including equality`() {
        val uid = InstrumentUid("existing")
        val profile = InstrumentProfile(uid, ProfileField("group", ProfileSource.OVERRIDE, now), true, null,
            emptySet(), null, false, false, false, null, null, null)
        val holding = Holding(uid, InstrumentType.ETF, 1.toBigDecimal(), 5.toBigDecimal(), profile)
        fun portfolio(value: Int, cash: Int) = PortfolioState(listOf(holding.copy(valueRub = value.toBigDecimal()),
            holding.copy(type = InstrumentType.SHARE, uid = InstrumentUid("share"),
                valueRub = (100 - value - cash).toBigDecimal())), cash.toBigDecimal())
        val universe = policy.universe.copy(bonds = emptySet())
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = universe)), state = portfolio(5, 10))
        service.report(true) shouldContain "нет потребности в новых фондах"
        view = view.copy(state = portfolio(10, 11))
        service.report(true) shouldContain "нет потребности в новых фондах"
        jobs.size shouldBe 0
        view = view.copy(state = portfolio(5, 11))
        service.report(true) shouldContain "доля фондов ниже цели"
        jobs.single().run()
        fundRequests shouldBe 1
        requests shouldBe 0
        boards shouldBe 0
    }
}
