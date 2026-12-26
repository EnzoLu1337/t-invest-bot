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
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.port.IdeaAdvisor
import ru.enzolu.invest.domain.port.IdeaCase
import ru.enzolu.invest.domain.port.IdeaThesis
import ru.enzolu.invest.domain.port.IdeaKind
import ru.enzolu.invest.domain.port.IdeaRisk
import ru.enzolu.invest.domain.port.IdeaAction
import ru.enzolu.invest.domain.port.IdeaSupport
import ru.enzolu.invest.domain.port.BoardQuote
import ru.enzolu.invest.domain.port.CandidateReview
import ru.enzolu.invest.domain.port.CandidateReviews
import ru.enzolu.invest.domain.port.CandidateKind
import ru.enzolu.invest.domain.port.CandidateLifecycle
import ru.enzolu.invest.domain.port.CandidateLifecycleEntry
import ru.enzolu.invest.domain.port.CandidateTransition
import ru.enzolu.invest.domain.port.Exclusion
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.CandidateFeeds
import ru.enzolu.invest.domain.port.CandidateExcerpt
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FinancialReading
import ru.enzolu.invest.domain.port.Indicator
import ru.enzolu.invest.domain.port.Issuer
import ru.enzolu.invest.domain.port.CompanyFigures
import ru.enzolu.invest.domain.port.DailyHeadlines
import ru.enzolu.invest.domain.port.WeeklyFigures
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.digest.analysis.CandidateInsights
import ru.enzolu.invest.digest.analysis.CandidateResearch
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
import ru.enzolu.invest.digest.render.WeeklyScreenStatus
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
import ru.enzolu.invest.domain.port.ShareNeed
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.WatchCandidate
import ru.enzolu.invest.domain.port.WatchOrigin
import ru.enzolu.invest.domain.port.WatchStatus
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class ShareIdeasTest {
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private val evening = Instant.parse("2026-12-17T16:15:00Z")
    private val cash = Money.of("100", CurrencyCode.RUB)
    private val account = Account(1, "private", AccountKind.REAL, "private", true, BrokerAccountType.IIS)
    private val snapshot = PortfolioSnapshot(1, LocalDate.parse("2026-12-17"), now, cash, cash, emptyList())
    private var sync = AccountSync(account, snapshot, ConsistencyReport(emptyList(), true), emptyMap(), 0)
    private val policy = (FilePolicySource(Path.of(requireNotNull(javaClass.getResource("/policy.yaml")).toURI()))
        .load() as PolicyLoad.Loaded).policy
    private var view = PolicyView(PolicyLoad.Loaded(policy), emptyList(), emptyList(), emptyMap(), null,
        null, emptyList(), state = PortfolioState(emptyList(), cash.amount))
    private var stored: ShareScreen? = null
    private var previousStored: ShareScreen? = null
    private val repo = object : ShareScreens {
        override fun find(week: LocalDate) = when {
            stored?.week == week -> stored
            previousStored?.week == week -> previousStored
            else -> null
        }
        override fun save(screen: ShareScreen): Boolean {
            check(stored == null)
            stored = screen
            return true
        }
    }
    private var requests = 0
    private var publicCodes = setOf("ABC", "DEF", "GHI")
    private var fail = false
    private var shareSessions = 20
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
    private var verifiedBond = false
    private var bondUpdated = now.minusSeconds(86400)
    private val dailyReads = mutableListOf<Pair<String, LocalDate>>()
    private var dailyBars: (DailyBar) -> List<DailyBar> = { listOf(it) }
    private fun List<DailyBar>.session(from: LocalDate, end: LocalDate): List<DailyBar> {
        if (from != end) return this
        dailyReads.add(first().secid to end)
        return dailyBars(first())
    }
    private var bondDuration: Int? = 730
    private var bondYield = 15.toBigDecimal()
    private var liveCurveReads = 0
    private val storedCurveDates = mutableListOf<LocalDate>()
    private var storedCurve: (LocalDate) -> List<GCurvePoint> = { date ->
        listOf(1, 3).map { GCurvePoint(date, it.toBigDecimal(), 14.toBigDecimal()) }
    }
    private fun screener(corporate: Boolean): BondScreener {
        val listing = if (corporate) issue.copy(classCode = "TQCB", ticker = "RU0000000011",
            isin = "RU0000000011", sector = "energy") else issue
        val quoted = if (verifiedBond) listing.copy(nominal = Money.of("1000", CurrencyCode.RUB),
            updatedAt = bondUpdated, bondTickPoints = "0.01".toBigDecimal()) else listing
        return BondScreener({ listOf(BondListing(quoted, true)) }, { board, date ->
            board shouldBe listing.classCode
            boards++
            listOf(BondClose(listing.ticker, date.plusYears(3), 15.toBigDecimal(), 730, 5000000.toBigDecimal()))
        }, { date -> liveCurveReads++; listOf(1, 3).map { GCurvePoint(date, it.toBigDecimal(), 14.toBigDecimal()) } },
            { SecurityInfo(it.ticker, "1228", null, null, false, false, now, if (corporate) "exchange_bond" else "ofz_bond", qualifiedOnly = false) },
            { item, from, end -> generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
                .take(20).map { DailyBar(item.ticker, item.classCode, it, 100.toBigDecimal(), QuoteUnit.PERCENT_OF_NOMINAL,
                    5000000.toBigDecimal(), if (verifiedBond) 15.toBigDecimal() else null, bondYield, bondDuration) }
                .toList().session(from, end)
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
        "exchange_ppif", qualifiedOnly = false) }, { code, from, end ->
        generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
            .take(20).map { DailyBar(code, "TQBR", it, 1.toBigDecimal(), QuoteUnit.CURRENCY, 50000000.toBigDecimal()) }
            .toList().session(from, end)
    })
    private val candidateRows = mutableListOf<WatchCandidate>()
    private val candidateStore = object : Watchlist {
        override fun entries() = watched
        override fun add(item: Watched) = watched.add(item)
        override fun remove(uid: InstrumentUid) = watched.removeIf { it.uid == uid }
        override fun candidates() = candidateRows.toList()
    }
    private val reviews = mutableListOf<CandidateReview>()
    private val lifecycleRows = mutableListOf<CandidateLifecycleEntry>()
    private val lifecycle = object : CandidateLifecycle {
        override fun save(entry: CandidateLifecycleEntry): Boolean {
            if (lifecycleRows.any { it.week == entry.week && it.uid == entry.uid && it.kind == entry.kind }) return false
            lifecycleRows += entry
            return true
        }
        override fun find(week: LocalDate) = lifecycleRows.filter { it.week == week }
    }
    private val feeds = mutableListOf<MoexMarket>()
    private var failedMarket: MoexMarket? = null
    private var nominal = "SUR"
    private var shareDay = LocalDate.parse("2026-12-16")
    private val research = CandidateResearch(object : CandidateReviews {
        override fun current(day: LocalDate) = reviews.toList()
        override fun save(review: CandidateReview) = reviews.add(review)
    }, { market ->
        feeds.add(market)
        check(market != failedMarket) { "private-error" }
        val date = LocalDate.parse("2026-12-16")
        if (market == MoexMarket.SHARES) {
            listOf(BoardQuote("TQBR", "ABC", "ABC", shareDay, 25.toBigDecimal(), 10, 1, "SUR")) +
                (1..6).map { BoardQuote("TQBR", "FUND$it", "isin$it", date, 3.toBigDecimal(), 1, 2, "SUR") }
        } else listOf(BoardQuote("TQOB", issue.ticker, requireNotNull(issue.isin), date, 95.toBigDecimal(),
            1, 1, "SUR", date.plusYears(3), nominal))
    }, clock)
    private var news: DailyHeadlines? = null
    private var weekly: WeeklyFigures? = null
    private var newsCalls = 0
    private var financialCalls = 0
    private var failNews = false
    private var failData = false
    private var failArticle = false
    private val articles = mutableListOf<Int>()
    private val restriction = "Для ценной бумаги ABC Банк с торгового дня 18.12.2026 " +
        "в ходе Основной торговой сессии применяется следующее ограничение: +10% от расчетной цены."
    private val excerpts = mutableListOf<CandidateExcerpt>()
    private var mirrorText: String? = restriction
    private val mirrors = mutableListOf<Int>()
    private var reportReads = 0
    private var issuerRows = listOf<FinancialObservation>()
    private var reportsUnavailable = false
    private val insights = CandidateInsights(object : CandidateFeeds {
        override fun save(excerpt: CandidateExcerpt) = excerpts.add(excerpt)
        override fun excerpts(at: Instant) = excerpts.toList()
        override fun save(news: DailyHeadlines): Boolean { this@ShareIdeasTest.news = news; return true }
        override fun save(companies: WeeklyFigures): Boolean { weekly = companies; return true }
        override fun news(at: Instant) = news
        override fun figures(at: Instant) = weekly
    }, object : NewsSource {
        override fun article(expected: Headline): Publication {
            articles.add(expected.id)
            check(!failArticle || expected.id != 105) { "private-error" }
            return Publication(restriction, now)
        }

        override fun headlines(): NewsPage {
            newsCalls++
            check(!failNews) { "private-error" }
            return NewsPage(listOf(Headline(101, "ABC <test> & ABC", now),
                Headline(102, "FUND3P unrelated", now),
                Headline(103, "ABC stale", now.minusSeconds(3 * 86400)),
                Headline(104, "FUND3 future", now.plusSeconds(5)),
                Headline(105, "RU000A0JTK38 schedule", now.minusSeconds(86400))), false)
        }
    }, {
        financialCalls++
        check(!failData) { "private-error" }
        listOf(CompanyFigures(InstrumentUid("ABC"), "ABC", "ABC", AssetFigures("a",
            mapOf(Ttm.REVENUE to cash, Ttm.FCF to -cash), null)))
    }, clock, {
        reportReads++
        check(!reportsUnavailable) { "private-error" }
        issuerRows.groupBy { it.issuer }
    }) { item ->
        mirrors.add(item.id)
        mirrorText?.let { FetchedPage("https://www.moex.com/n${item.id}", it, now) }
    }
    private val service = service(screener(false))
    private fun service(bondScreen: BondScreener, advisor: IdeaAdvisor? = null) =
        serviceForAccounts(bondScreen, advisor) { listOf(StoredAccount(account, sync)) }

    private fun serviceForAccounts(
        bondScreen: BondScreener,
        advisor: IdeaAdvisor? = null,
        screenClock: Clock = clock,
        accountRows: () -> List<StoredAccount>,
    ) = ShareIdeas(accountRows, { watched }, { view }, repo,
        ShareScreener({ requests++; check(!fail) { "private-error" }; publicCodes }, { codes ->
            codes.mapIndexed { i, code -> ShareMetric(InstrumentUid(code), code, code, "financial", false,
                (i+1).toBigDecimal(), 5.toBigDecimal(), null, null) }
        }, { code -> SecurityInfo(code, "issuer", null, null, false, false, now, qualifiedOnly = false) },
        { code, from, end -> generateSequence(end, ru.enzolu.invest.digest.analysis.MarketCalendar::previousTradingDay)
            .take(shareSessions).map { DailyBar(code, "TQBR", it, 1.toBigDecimal(), QuoteUnit.CURRENCY, 50000000.toBigDecimal()) }
            .toList().session(from, end)
        }, { InstrumentActions(emptyList()) }), screenClock, { jobs.add(it) }, { overrides },
        bondRepo, bondScreen, { codes -> codes.map { code ->
            BondSchedule(code, CurrencyCode.RUB, emptyList(), listOf(Amortization(
                snapshot.tradingDate.plusDays(maturity), 100.toBigDecimal(), true)), emptyList(), now)
        } }, fundRepo, fundScreen, research, insights, advisor, lifecycle, candidateStore,
        storedCurve = { date -> storedCurveDates.add(date); storedCurve(date) })

    @Test
    fun `shared ranking reads saved candidates without publishing blocked or excluded rows`() {
        val week = FinancialObservation.weekOf(now)
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 3, 3, 3, listOf(
            ScreenCandidate(InstrumentUid("ABC"), "ABC", "ABC", "financial", "issuer", false,
                1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("PE")),
            ScreenCandidate(InstrumentUid("EX"), "EX", "EX", "financial", "issuer", false,
                1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("PE")),
            ScreenCandidate(InstrumentUid("WATCH"), "WATCH", "WATCH", "financial", "issuer", false,
                1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("PE")),
        ))
        reviews += CandidateReview(InstrumentUid("EX"), now, BoardQuote("TQBR", "EX", "EX", shareDay,
            1.toBigDecimal(), 1, 1, "SUR"), Exclusion.MATURED, shareDay.plusDays(60))
        watched += Watched(InstrumentUid("WATCH"), "WATCH", "TQBR", "WATCH")
        val before = stored

        service.rankingCandidates(now).map { it.ticker } shouldBe listOf("ABC")
        stored shouldBe before
        reviews.size shouldBe 1

        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(exclude = setOf("ABC")))))
        service.rankingCandidates(now) shouldBe emptyList()
    }

    @Test
    fun `shared ranking labels new and changed candidates from the prior week`() {
        val week = FinancialObservation.weekOf(now)
        val candidate = ScreenCandidate(InstrumentUid("ABC"), "ABC", "ABC", "financial", "issuer", false,
            1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("PE", "ROE"))
        previousStored = ShareScreen(week.minusDays(7), shareDay.minusDays(7), ShareNeed.UNDERWEIGHT, 3, 3, 3,
            listOf(candidate.copy(reasons = setOf("PE"))))
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 3, 3, 3, listOf(candidate))

        service.rankingCandidates(now).single().status shouldBe "изменённый отбор"

        previousStored = null
        service.rankingCandidates(now).single().status shouldBe "новая идея"
    }

    @Test
    fun `shared ranking detects identity and screening evidence changes at the same score`() {
        val week = FinancialObservation.weekOf(now)
        previousStored = ShareScreen(week.minusDays(7), shareDay.minusDays(7), ShareNeed.UNDERWEIGHT, 3, 3, 3,
            listOf(candidate("ABC", "ABC", setOf("PE"))))
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 3, 3, 3,
            listOf(candidate("ABX", "ABX", setOf("ROE"))))

        service.rankingCandidates(now).single().status shouldBe "изменённый отбор"
    }

    private fun candidate(ticker: String, isin: String, reasons: Set<String>) =
        ScreenCandidate(InstrumentUid("ABC"), ticker, isin, "financial", "issuer", false,
            1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, reasons)

    private fun reviewScreenStatus(): WeeklyScreenStatus {
        val statuses = mutableListOf<WeeklyScreenStatus>()
        service.reviewCandidates(now, mapOf(1L to "A1")) { statuses.add(it) }
        return statuses.single()
    }

    @Test
    fun `review distinguishes missing stale empty eligible and filtered weekly screens without starting selection`() {
        val week = FinancialObservation.weekOf(now)
        val share = candidate("ABC", "ABC", setOf("PE"))
        reviewScreenStatus() shouldBe WeeklyScreenStatus.NO_SCREEN
        previousStored = ShareScreen(week.minusDays(7), shareDay.minusDays(7), ShareNeed.UNDERWEIGHT, 3, 3, 1, listOf(share))
        reviewScreenStatus() shouldBe WeeklyScreenStatus.STALE
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 3, 3, 1, emptyList())
        reviewScreenStatus() shouldBe WeeklyScreenStatus.EMPTY
        stored = stored!!.copy(candidates = listOf(share))
        reviewScreenStatus() shouldBe WeeklyScreenStatus.ELIGIBLE
        watched.add(Watched(share.uid, share.ticker, "TQBR", share.isin))
        reviewScreenStatus() shouldBe WeeklyScreenStatus.FILTERED
        jobs.size shouldBe 0
        requests shouldBe 0
        service.lastScreenState() shouldBe "IDLE"
    }

    @Test
    fun `saved share drawdown remains visible without inflating ranking review evidence or lifecycle score`() {
        val week = FinancialObservation.weekOf(now)
        val share = candidate("ABC", "ABC", setOf("PE", "ROE", "LIQUID", "DRAWDOWN"))
            .copy(turnover = 50_000_000.toBigDecimal(), drawdown = "-0.10".toBigDecimal())
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 3, 3, 1, listOf(share))

        service.rankingCandidates(now).single().score shouldBe 3
        val review = service.reviewCandidates(now, mapOf(1L to "A1")).single()
        review.attributes["screenScore"] shouldBe "3"
        review.evidence.single().value shouldBe 3.toBigDecimal()
        review.attributes["drawdown"] shouldBe "-0.10"
        service.recordOfficialLifecycle(now)
        lifecycleRows.single().score shouldBe 3
        val text = service.report(false)
        text shouldContain "3 из 5 баллов"
        text shouldContain "Риск"
        text shouldContain "250 сессий"
        stored!!.candidates.single() shouldBe share
        jobs.size shouldBe 0
    }

    @Test
    fun `official lifecycle persists visible transitions and remains duplicate safe`() {
        val week = FinancialObservation.weekOf(now)
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 1, 1, 1, listOf(
            ScreenCandidate(InstrumentUid("ABC"), "ABC", "ABC", "financial", "issuer", false,
                1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("PE")),
        ))

        service.recordOfficialLifecycle(now)
        lifecycleRows.single().let {
            it.week shouldBe week
            it.uid shouldBe InstrumentUid("ABC")
            it.kind shouldBe CandidateKind.SHARE
            it.status shouldBe CandidateTransition.NEW
        }
        service.recordOfficialLifecycle(now)
        lifecycleRows.size shouldBe 1
    }

    @Test
    fun `official lifecycle records identity reason and policy differences`() {
        val week = FinancialObservation.weekOf(now)
        previousStored = ShareScreen(week.minusDays(7), shareDay.minusDays(7), ShareNeed.UNDERWEIGHT, 1, 1, 1, listOf(
            ScreenCandidate(InstrumentUid("ABC"), "OLD", "OLD", "financial", "issuer", false,
                1.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("PE")),
        ))
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 1, 1, 1, listOf(
            ScreenCandidate(InstrumentUid("ABC"), "NEW", "NEW", "financial", "issuer", true,
                2.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("ROE")),
        ))

        service.recordOfficialLifecycle(now)

        lifecycleRows.single().reason shouldBe "identity,reasons,policy"
    }

    @Test
    fun `legacy lifecycle fingerprints do not invent change categories`() {
        val week = FinancialObservation.weekOf(now)
        lifecycleRows += CandidateLifecycleEntry(week.minusDays(7), InstrumentUid("ABC"), CandidateKind.SHARE,
            1, CandidateTransition.NEW, "weekly-screen", now.minusSeconds(7 * 86400), "legacy-fingerprint")
        stored = ShareScreen(week, shareDay, ShareNeed.UNDERWEIGHT, 1, 1, 1, listOf(
            ScreenCandidate(InstrumentUid("ABC"), "NEW", "NEW", "financial", "issuer", true,
                2.toBigDecimal(), 5.toBigDecimal(), 100.toBigDecimal(), null, setOf("ROE")),
        ))

        service.recordOfficialLifecycle(now)

        lifecycleRows.last().reason shouldBe "weekly-screen"
    }

    @Test fun `only explicit refresh schedules work and weekly list is rechecked on read`() {
        val missing = service.report(false)
        missing shouldContain "нет отбора"
        missing shouldContain "акции, облигации, фонды"
        missing shouldContain "/ideas screen"
        service.lastScreen().detail shouldContain "после запуска бота"
        service.lastScreenState() shouldBe "IDLE"
        jobs.size shouldBe 0
        repeat(2) { service.report(true) shouldContain "Отбор запущен" }
        jobs.single().run()
        service.lastScreenState() shouldBe "SAVED"
        val text = service.report(true)
        service.lastScreenState() shouldBe "ALREADY_SAVED"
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
        service.lastScreenState() shouldBe "BUDGET_USED"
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
        service.lastScreenState() shouldBe "NO_NEED"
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

    @Test fun `stored picks get a separate exchange review even after the weekly budget is spent`() {
        service.report(true)
        jobs.single().run()
        feeds.size shouldBe 2
        reviews.size shouldBe 5
        reviews.clear()
        feeds.clear()
        val pending = service.report(false)
        pending shouldContain "Сверка с Мосбиржей"
        pending shouldContain "нет данных"
        feeds.size shouldBe 0
        repeat(2) { service.report(true) shouldContain "Сверка запущена" }
        jobs.removeLast().run()
        val report = service.report(true)
        report shouldContain "лот 10"
        report shouldContain "95% номинала"
        report shouldContain "FUND3"
        feeds.toSet() shouldBe setOf(MoexMarket.SHARES, MoexMarket.BONDS)
        feeds.size shouldBe 2
        reviews.size shouldBe 5
        jobs.size shouldBe 1
        requests shouldBe 1
    }

    @Test fun `one failed feed keeps the other evidence and backs off without a rejection`() {
        failedMarket = MoexMarket.SHARES
        service.report(true)
        jobs.single().run()
        val report = service.report(true)
        report shouldContain "через час"
        report shouldNotContain "private-error"
        report shouldContain "95% номинала"
        reviews.single().reason shouldBe null
        jobs.size shouldBe 1
    }

    @Test fun `stale quotes and mismatched identities remain unknown`() {
        shareDay = shareDay.minusDays(1)
        service.report(true)
        jobs.single().run()
        reviews.none { it.uid.value == "ABC" } shouldBe true
        val share = requireNotNull(stored)
        stored = share.copy(candidates = share.candidates.map { it.copy(isin = "different") })
        shareDay = shareDay.plusDays(1)
        service(screener(false)).report(true)
        jobs.last().run()
        reviews.none { it.uid.value == "ABC" } shouldBe true
        reviews.none { it.reason != null } shouldBe true
    }

    @Test fun `foreign nominal is rejected with a cooldown and never refills the spent slot`() {
        nominal = "USD"
        service.report(true)
        jobs.single().run()
        val rejected = reviews.single { it.reason != null }
        rejected.reason shouldBe Exclusion.NON_RUB_NOMINAL
        rejected.cooldownUntil shouldBe snapshot.tradingDate.plusDays(60)
        val report = service.report(true)
        report shouldContain "номинал USD"
        report shouldNotContain "95% номинала"
        jobs.size shouldBe 1
        bonds = null
        service.report(true)
        jobs.last().run()
        requireNotNull(bonds).candidates.size shouldBe 0
    }

    @Test fun `a foreign settlement currency blocks a new UID for the same issue without changing manual watches`() {
        val check = CandidateReview(InstrumentUid("another"), now,
            BoardQuote("TQBR", "OTHER", "ABC", shareDay, 25.toBigDecimal(), 10, 1, "USD"),
            Exclusion.NON_RUB_SETTLEMENT, snapshot.tradingDate.plusDays(60))
        reviews.add(check)
        service.report(true)
        jobs.single().run()
        requireNotNull(stored).candidates.size shouldBe 0
        watched.size shouldBe 0
        service.report(false) shouldNotContain "ABC"
    }

    @Test fun `candidate facts and exchange mentions remain available when all slots are taken`() {
        service.report(true)
        jobs.single().run()
        val report = service.report(false)
        report shouldContain "Финансы акций"
        report shouldContain "Публикации Мосбиржи"
        report shouldContain "отрицательный свободный денежный поток"
        report shouldContain "ABC &lt;test&gt; &amp; ABC"
        report shouldContain "https://www.moex.com/n105"
        report shouldNotContain "unrelated"
        report shouldNotContain "stale"
        report shouldNotContain "future"
        service.report(true)
        jobs.size shouldBe 1
        newsCalls shouldBe 1
        financialCalls shouldBe 1
        watched.add(Watched(InstrumentUid("ABC"), "ABC", "TQBR", null))
        service.report(false) shouldNotContain "ABC"
    }

    @Test fun `missing context fills once after exchange verification without repeating selection or board lookups`() {
        service.report(true)
        jobs.single().run()
        news = null
        weekly = null
        service.report(false) shouldContain "нет сводки"
        newsCalls shouldBe 1
        financialCalls shouldBe 1
        repeat(2) { service.report(true) shouldContain "Исследование запущено" }
        jobs.removeLast().run()
        feeds.size shouldBe 2
        requests shouldBe 1
        newsCalls shouldBe 2
        financialCalls shouldBe 2
        service.report(false) shouldContain "отрицательный свободный денежный поток"
    }

    @Test fun `missing news backs off independently without hiding figures or excluding listings`() {
        failNews = true
        service.report(true)
        jobs.single().run()
        val report = service.report(true)
        report shouldContain "через час"
        report shouldContain "отрицательный свободный денежный поток"
        report shouldNotContain "private-error"
        jobs.size shouldBe 1
        reviews.none { it.reason != null } shouldBe true
    }

    @Test fun `broker failure preserves news and a conflicting identity cannot supply financial risks`() {
        failData = true
        service.report(true)
        jobs.single().run()
        val report = service.report(true)
        report shouldContain "https://www.moex.com/n101"
        report shouldContain "через час"
        report shouldNotContain "private-error"
        jobs.size shouldBe 1
        weekly = WeeklyFigures(now, listOf(CompanyFigures(InstrumentUid("ABC"), "ABC", "wrong",
            AssetFigures("a", mapOf(Ttm.FCF to -cash), null))))
        service.report(false) shouldNotContain "отрицательный свободный денежный поток"
    }

    @Test fun `issuer names are tentative and never promoted to exact security codes`() {
        service.report(true)
        jobs.single().run()
        val shares = requireNotNull(stored)
        stored = shares.copy(candidates = shares.candidates.map { it.copy(issuer = "484") })
        news = DailyHeadlines(now, NewsPage(listOf(Headline(201, "Сбербанк изменил условия", now),
            Headline(202, "Сбербанк-Сервис", now)), true))
        val report = service.report(false)
        report shouldContain "неполная лента"
        report shouldContain "возможно, об эмитенте"
        report shouldContain "https://www.moex.com/n201"
        report shouldNotContain "https://www.moex.com/n202"
    }

    @Test fun `offline ideas display a checked limit only after background verification`() {
        service.report(true)
        articles.size shouldBe 0
        jobs.single().run()
        val report = service.report(false)
        articles shouldBe listOf(105, 101)
        mirrors shouldBe articles
        report shouldContain "Лимит основной сессии +10% от расчётной цены"
        report shouldContain "18.12.2026"
        report shouldNotContain "Банк с торгового"
        service.report(true)
        jobs.size shouldBe 1
        articles.size shouldBe 2
    }

    @Test fun `missing mirrors back off independently and only missing evidence is refetched`() {
        mirrorText = null
        service.report(true)
        jobs.single().run()
        val report = service.report(true)
        report shouldContain "через час"
        report shouldContain "только ISS"
        report shouldNotContain "Лимит основной сессии"
        report shouldNotContain "расхождение"
        jobs.size shouldBe 1
        excerpts.size shouldBe 2
        service.report(false)
        articles.size shouldBe 2
        mirrors.size shouldBe 2
    }

    @Test fun `stored articles can be completed independently of weekly slots`() {
        service.report(true)
        jobs.single().run()
        excerpts.removeIf { it.id == 101 && it.source.name == "WEBSITE" }
        mirrorText = restriction.replace("+10%", "+15%")
        service.report(false) shouldNotContain "Лимит основной сессии"
        service.report(true) shouldContain "Исследование запущено"
        jobs.last().run()
        articles.size shouldBe 2
        mirrors shouldBe listOf(105, 101, 101)
        newsCalls shouldBe 1
        financialCalls shouldBe 1
        val report = service.report(false)
        report shouldContain "расхождение"
        report shouldNotContain "Лимит основной сессии"
        report shouldNotContain "+15%"
    }

    @Test fun `missing ISS counts against budget and blocks its mirror only`() {
        failArticle = true
        service.report(true)
        jobs.single().run()
        val report = service.report(true)
        report shouldContain "через час"
        report shouldContain "Лимит основной сессии"
        report shouldNotContain "private-error"
        jobs.size shouldBe 1
        articles shouldBe listOf(105, 101)
        mirrors shouldBe listOf(101)
    }

    @Test fun `ideas distinguish missing issuer coverage from broker coverage`() {
        service.report(true)
        jobs.single().run()
        val report = service.report(false)
        report shouldContain "Отчёты компаний"
        report shouldContain "Нет совпадений по тикеру и ISIN"
        report shouldContain "Финансы акций"
        jobs.size shouldBe 1
    }

    private fun replaceShare(ticker: String, isin: String) {
        val batch = requireNotNull(stored)
        stored = batch.copy(candidates = listOf(batch.candidates.first().copy(ticker = ticker, isin = isin)))
    }

    @Test fun `official quarterly results remain separate from broker TTM and show the original period link`() {
        service.report(true)
        jobs.single().run()
        replaceShare("YDEX", "RU000A107T19")
        weekly = null
        issuerRows = listOf(FinancialObservation(Issuer.YDEX, now, LocalDate.parse("2026-09-30"),
            mapOf(Indicator.ADJUSTED_EBITDA to FinancialReading(12000000.toBigDecimal(), 10000000.toBigDecimal()),
                Indicator.PROFIT to FinancialReading((-5000000).toBigDecimal(), null))))
        val report = service.report(false)
        report shouldContain "нет сводки за неделю"
        report shouldContain "YDEX · III кв. 2026"
        report shouldContain "https://ir.yandex.ru/financial-releases?year=2026&amp;report=q3"
        report shouldContain "Скорректированная EBITDA 10 млн ₽ → 12 млн ₽"
        report shouldContain "Чистая прибыль -5 млн ₽"
        report shouldNotContain "расхождение"
        reportReads shouldBe 1
        jobs.size shouldBe 1
    }

    @Test fun `issuer statements require exact identity and a current weekly check with no stale fallback`() {
        service.report(true)
        jobs.single().run()
        val annual = FinancialObservation(Issuer.GMKN, now, LocalDate.parse("2025-12-31"),
            mapOf(Indicator.LEVERAGE to FinancialReading("1.8".toBigDecimal(), null),
                Indicator.NET_DEBT to FinancialReading(16000000.toBigDecimal(), 12000000.toBigDecimal())))
        issuerRows = listOf(annual)
        replaceShare("GMKN", "RU000A0JPKH7")
        service.report(false) shouldNotContain "Чистый долг"
        reportReads shouldBe 0
        replaceShare("GMKN", "RU0007288411")
        val report = service.report(false)
        report shouldContain "GMKN · 2025 год"
        report shouldContain "Чистый долг 12 млн $ → 16 млн $"
        report shouldContain "Чистый долг / EBITDA 1,8×"
        for (invalid in listOf(now.minusSeconds(7 * 86400), now.plusSeconds(1))) {
            issuerRows = listOf(annual.copy(checkedAt = invalid))
            service.report(false) shouldContain "GMKN · нет проверки за неделю"
            service.report(false) shouldNotContain "Чистый долг"
        }
        reportsUnavailable = true
        val partial = service.report(false)
        partial shouldContain "Отчёты компаний недоступны"
        partial shouldContain "Публикации Мосбиржи"
        partial shouldNotContain "private-error"
    }

    private fun decisions() = service.report(false).substringBefore("<b>Акции · MOEXBMI</b>")

    @Test fun `offline decisions cover each visible class once without mutating watches or scheduling work`() {
        service.report(true)
        jobs.single().run()
        val result = decisions()
        result shouldContain "<b>Разбор кандидатов</b>"
        result shouldContain "ABC · Отложить · отрицательный свободный поток за 12 месяцев"
        result shouldContain "${issue.ticker} · Наблюдать · доходность выше кривой ОФЗ"
        result shouldContain "FUND3 · Отложить · неизвестна комиссия фонда"
        result.lines().count { " · Отложить · " in it || " · Наблюдать · " in it } shouldBe 5
        result shouldNotContain "купить"
        watched.size shouldBe 0
        decisions() shouldBe result
        jobs.size shouldBe 1
        feeds.size shouldBe 2
        financialCalls shouldBe 1
        newsCalls shouldBe 1
    }

    private fun profit(value: Money) {
        val batch = requireNotNull(weekly)
        weekly = batch.copy(rows = batch.rows.map { it.copy(figures = it.figures.copy(amounts = mapOf(Ttm.PROFIT to value))) })
    }

    @Test fun `a fresh positive profit supports observation and losses or missing evidence only defer`() {
        service.report(true)
        jobs.single().run()
        profit(cash)
        decisions() shouldContain "ABC · Наблюдать · P/E ниже медианы сектора, за 12 месяцев есть прибыль"
        profit(-cash)
        decisions() shouldContain "ABC · Отложить · убыток за 12 месяцев"
        weekly = null
        decisions() shouldContain "ABC · Отложить · у брокера нет данных о прибыли за 12 месяцев"
        reviews.removeIf { it.uid.value == "ABC" }
        decisions() shouldContain "ABC · Отложить · нет актуальной сверки с биржей"
        reviews.none { it.reason != null } shouldBe true
        jobs.size shouldBe 1
    }

    @Test fun `conflict blocks only the matching instrument and missing news cannot imply clearance`() {
        mirrorText = restriction.replace("+10%", "+11%")
        service.report(true)
        jobs.single().run()
        profit(cash)
        val conflict = decisions()
        conflict shouldContain "ABC · Отложить · расходятся числа в публикациях Мосбиржи"
        conflict shouldContain "${issue.ticker} · Наблюдать"
        conflict shouldNotContain "+10%"
        conflict shouldNotContain "+11%"
        news = requireNotNull(news).copy(page = NewsPage(emptyList(), true))
        decisions() shouldContain "ABC · Отложить · лента Мосбиржи неполная"
        news = null
        decisions() shouldContain "ABC · Отложить · нет свежей ленты Мосбиржи"
        reviews.none { it.reason != null } shouldBe true
    }

    @Test fun `rejections appear once above the details and cannot also receive an observation`() {
        nominal = "USD"
        service.report(true)
        jobs.single().run()
        val first = decisions()
        first shouldContain "${issue.ticker} · Исключить до 15.02.2027 · номинал USD"
        first shouldNotContain "${issue.ticker} · Наблюдать"
        service.report(false).lines().count { "номинал USD" in it } shouldBe 1
        watched.add(Watched(issue.uid, issue.ticker, issue.classCode, issue.isin))
        decisions() shouldNotContain issue.ticker
    }

    @Test fun `current policy horizon and known fund fees are rechecked with the same weekly slots`() {
        service.report(true)
        jobs.single().run()
        val batch = requireNotNull(funds)
        funds = batch.copy(candidates = batch.candidates.map {
            it.copy(listing = it.listing.copy(fee = 1.toBigDecimal()), lowerFee = true)
        }, medianFee = 2.toBigDecimal())
        decisions() shouldContain "FUND3 · Наблюдать · комиссия ниже медианы"
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(strategic = policy.strategic.copy(horizonYears = 1))))
        decisions() shouldContain "${issue.ticker} · Отложить · дюрация длиннее горизонта"
        view = view.copy(load = PolicyLoad.Loaded(policy))
        val debt = requireNotNull(bonds)
        bonds = debt.copy(candidates = debt.candidates.map { it.copy(benchmark = it.yieldPercent) })
        decisions() shouldContain "${issue.ticker} · Отложить · доходность не выше кривой ОФЗ"
        jobs.size shouldBe 1
    }

    @Test fun `saved government issue leaves the review when the current policy permits only corporate bonds`() {
        service.report(true)
        jobs.single().run()
        val aliases = mapOf(1L to "A1")
        service.reviewCandidates(now, aliases).any { it.code == issue.ticker } shouldBe true
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(bonds = setOf("corporate")))))
        service.reviewCandidates(now, aliases).any { it.code == issue.ticker } shouldBe false
        service.candidateBuyContexts(now, aliases).values.any { it.instrument.uid == issue.uid } shouldBe false
        jobs.size shouldBe 1
    }

    private fun verifiedBondIdeas(): ShareIdeas {
        verifiedBond = true
        view = view.copy(state = PortfolioState(emptyList(), 100000.toBigDecimal()))
        val selected = service(screener(false))
        selected.report(true)
        jobs.single().run()
        val index = reviews.indexOfFirst { it.uid == issue.uid }
        check(index >= 0)
        reviews[index] = reviews[index].copy(quote = reviews[index].quote.copy(price = 100.toBigDecimal()))
        val screen = requireNotNull(bonds)
        bonds = screen.copy(candidates = screen.candidates.map { it.copy(liquid = true) })
        return selected
    }

    @Test fun `1915 digest uses the new main close of each asset class while the board still shows yesterday`() {
        bondUpdated = now
        publicCodes = setOf("ABC", "DEF", "GHI", "JKL", "MNO")
        watched.add(Watched(InstrumentUid("DEF"), "DEF", "TQBR", "DEF"))
        val selected = verifiedBondIdeas()
        val originals = reviews.toList()
        dailyBars = { bar ->
            val close = when (bar.secid) {
                "ABC" -> 7
                "DEF" -> error("private-error")
                issue.ticker -> 99
                else -> 2
            }
            listOf(bar.copy(close = close.toBigDecimal()))
        }
        val day = snapshot.tradingDate
        val contexts = selected.candidateBuyContexts(evening, mapOf(1L to "A1")).values.associateBy { it.binding.code }
        val share = contexts.getValue("ABC")
        val bond = contexts.getValue(issue.ticker)
        val fund = contexts.getValue("FUND3")
        share.priceRub.compareTo(7.toBigDecimal()) shouldBe 0
        bond.priceRub.compareTo(1005.toBigDecimal()) shouldBe 0
        fund.priceRub.compareTo(2.toBigDecimal()) shouldBe 0
        share.attributes["checkPrice"] shouldBe "7"
        bond.attributes["checkPrice"] shouldBe "99"
        fund.attributes["checkPrice"] shouldBe "2"
        fund.attributes["price"] shouldBe "2"
        for (context in listOf(share, bond, fund)) {
            val close = context.facts.single { it.metric == FactMetric.CLOSE_TO }
            close.date shouldBe day
            close.fetchedAt shouldBe null
            close.observedAt shouldBe null
            (close.value as FactValue.Decimal).amount.compareTo(context.priceRub) shouldBe 0
            context.tradeEvidence.getValue(close.id).date shouldBe day
        }
        requireNotNull(bond.bondQuote).date shouldBe day
        bond.facts.map { it.date }.distinct() shouldBe listOf(day)
        storedCurveDates shouldBe listOf(day)
        dailyReads.map { it.second }.distinct() shouldBe listOf(day)
        reviews shouldBe originals
        selected.candidateBuyContexts(evening.plusSeconds(60), mapOf(1L to "A1"))
        dailyReads.count { it.first == "ABC" } shouldBe 1
        dailyReads.count { it.first == "DEF" } shouldBe 1
        requests shouldBe 1
    }

    @Test fun `same session cross checks are decimal comparisons and never tolerate a price change`() {
        val selected = verifiedBondIdeas()
        for (i in reviews.indices) {
            val item = reviews[i]
            val price = if (item.uid == issue.uid) "100.00" else "1.00"
            reviews[i] = item.copy(quote = item.quote.copy(price = price.toBigDecimal()))
        }
        fun assets() = selected.candidateBuyContexts(now, mapOf(1L to "A1")).values.map { it.instrument.type }.toSet()
        assets() shouldBe setOf(InstrumentType.SHARE, InstrumentType.BOND, InstrumentType.ETF)
        for (i in reviews.indices) {
            val item = reviews[i]
            reviews[i] = item.copy(quote = item.quote.copy(price = item.quote.price + 1.toBigDecimal()))
        }
        assets() shouldBe emptySet()
    }

    @Test fun `evening rejects missing stale duplicate zero volume and mismatched market bars without carrying a price forward`() {
        bondUpdated = now
        val selected = verifiedBondIdeas()
        val alternatives: List<(DailyBar) -> List<DailyBar>> = listOf(
            { emptyList() },
            { listOf(it.copy(date = shareDay)) },
            { listOf(it, it) },
            { listOf(it.copy(tradedValue = 0.toBigDecimal())) },
            { listOf(it.copy(tradedValue = null)) },
            { listOf(it.copy(unit = QuoteUnit.POINTS)) },
            { listOf(it.copy(secid = "WRONG")) },
            { listOf(it.copy(board = "WRONG")) },
        )
        for (bars in alternatives) {
            dailyBars = bars
            val restarted = service(screener(false))
            restarted.candidateBuyContexts(evening, mapOf(1L to "A1")).isEmpty() shouldBe true
        }
        dailyBars = { listOf(it) }
        for (i in reviews.indices) {
            val record = reviews[i]
            reviews[i] = record.copy(quote = record.quote.copy(currency = "USD"))
        }
        selected.candidateBuyContexts(evening, mapOf(1L to "A1")).isEmpty() shouldBe true
    }

    @Test fun `share source outage after restart does not block the rest of the review or repeat failed market lookups`() {
        bondUpdated = now
        verifiedBondIdeas()
        fail = true
        val restarted = service(screener(false))
        repeat(2) {
            val candidates = restarted.candidateBuyContexts(evening, mapOf(1L to "A1")).values
            candidates.any { it.instrument.type == InstrumentType.SHARE } shouldBe false
            candidates.any { it.instrument.type == InstrumentType.BOND } shouldBe true
        }
        requests shouldBe 2
    }

    @Test fun `screened bond stores exact dated quote and only uses its curve for valuation`() {
        val selected = verifiedBondIdeas()
        val context = selected.candidateBuyContexts(now, mapOf(1L to "A1")).values.single { it.instrument.uid == issue.uid }
        context.priceRub.compareTo(1015.toBigDecimal()) shouldBe 0
        context.benchmark shouldBe null
        context.facts.single { it.metric == FactMetric.CURVE_YIELD }.dimension shouldBe "730"
        context.facts.map { it.date }.distinct() shouldBe listOf(shareDay)
        context.tradeEvidence.values.map { it.date }.distinct() shouldBe listOf(shareDay)
        storedCurveDates shouldBe listOf(shareDay)
        liveCurveReads shouldBe 1
        val proof = requireNotNull(context.bondQuote)
        proof.date shouldBe shareDay
        proof.cleanPoints.compareTo(100.toBigDecimal()) shouldBe 0
        proof.accruedRub.compareTo(15.toBigDecimal()) shouldBe 0
        proof.tickPoints shouldBe "0.01".toBigDecimal()
    }

    @Test fun `bond valuation recomputes current issue and curve from the quote session without changing weekly history`() {
        val selected = verifiedBondIdeas()
        val screen = requireNotNull(bonds).copy(asOf = shareDay.minusDays(1))
        bonds = screen
        bondDuration = 365
        bondYield = 16.toBigDecimal()
        storedCurve = { day -> listOf(GCurvePoint(day, 1.toBigDecimal(), 11.toBigDecimal()),
            GCurvePoint(day, 3.toBigDecimal(), 13.toBigDecimal())) }
        val context = selected.candidateBuyContexts(now, mapOf(1L to "A1")).values.single { it.instrument.uid == issue.uid }
        val curve = context.facts.single { it.metric == FactMetric.CURVE_YIELD }
        val issueYield = context.facts.single { it.metric == FactMetric.BOND_YIELD }
        curve.dimension shouldBe "365"
        (curve.value as FactValue.Decimal).amount.compareTo(11.toBigDecimal()) shouldBe 0
        (issueYield.value as FactValue.Decimal).amount.compareTo(16.toBigDecimal()) shouldBe 0
        context.attributes["curveYield"] shouldBe "11"
        context.attributes["durationDays"] shouldBe "365"
        context.attributes["yieldPercent"] shouldBe "16"
        context.facts.map { it.date }.distinct() shouldBe listOf(shareDay)
        storedCurveDates shouldBe listOf(shareDay)
        liveCurveReads shouldBe 1
        bonds shouldBe screen
    }

    @Test fun `bond proof rejects conflicting or missing duration stale incomplete and ambiguous curves and stale close`() {
        val selected = verifiedBondIdeas()
        fun hasProof(at: Instant = now) =
            selected.candidateBuyContexts(at, mapOf(1L to "A1")).values.any { it.instrument.uid == issue.uid }
        bondDuration = null
        hasProof() shouldBe false
        bondDuration = 365
        hasProof() shouldBe false
        bondDuration = 730
        val valid = storedCurve(shareDay)
        storedCurve = { emptyList() }
        hasProof() shouldBe false
        storedCurve = { valid.map { it.copy(date = it.date.minusDays(1)) } }
        hasProof() shouldBe false
        storedCurve = { valid + valid.first() }
        hasProof() shouldBe false
        storedCurve = { listOf(valid.last(), GCurvePoint(shareDay, 5.toBigDecimal(), 12.toBigDecimal())) }
        hasProof() shouldBe false
        storedCurve = { valid }
        hasProof(now.plusSeconds(8 * 3600)) shouldBe false
        liveCurveReads shouldBe 1
    }

    @Test fun `watched fund candidate binds exact close and local pro forma`() {
        service.report(true)
        jobs.single().run()
        val screen = requireNotNull(funds)
        val item = screen.candidates.single { it.listing.ticker == "FUND3" }
        val reviewIndex = reviews.indexOfFirst { it.uid == item.listing.uid }
        check(reviewIndex >= 0)
        reviews[reviewIndex] = reviews[reviewIndex].copy(quote = reviews[reviewIndex].quote.copy(price = 1.toBigDecimal()))
        candidateRows += WatchCandidate(item.listing.uid, item.listing.ticker, "TQBR", item.listing.isin,
            WatchOrigin.SCREEN, "funds", screen.need.name, item.score, status = WatchStatus.WATCHED,
            lastResearchedAt = now)

        val contexts = service.candidateBuyContexts(now, mapOf(1L to "A1"))

        contexts.values.single().instrument.type shouldBe InstrumentType.ETF
        contexts.values.single().binding.code shouldBe "FUND3"
        contexts.values.single().binding.accountRef shouldBe "A1"
        contexts.values.single().facts.all { it.accountRef == "A1" } shouldBe true
        contexts.values.single().priceRub shouldBe 1.toBigDecimal()
    }

    private fun savedShareCandidate() {
        val candidateUid = InstrumentUid("ABC")
        val candidate = ScreenCandidate(candidateUid, "ABC", "ABC", "financial", "issuer", false,
            1.toBigDecimal(), 5.toBigDecimal(), 50_000_000.toBigDecimal(), null, setOf("PE"),
            dividendYield = 7.5.toBigDecimal())
        stored = ShareScreen(FinancialObservation.weekOf(now), shareDay, ShareNeed.UNDERWEIGHT,
            1, 1, 1, listOf(candidate))
        candidateRows += WatchCandidate(candidateUid, "ABC", "TQBR", "ABC", WatchOrigin.SCREEN,
            "shares", ShareNeed.UNDERWEIGHT.name, 1, status = WatchStatus.WATCHED, lastResearchedAt = now)
        reviews += CandidateReview(candidateUid, now,
            BoardQuote("TQBR", "ABC", "ABC", shareDay, 1.toBigDecimal(), 1, 1, "RUB"),
            null, shareDay.plusDays(60))
    }

    @Test fun `weekly broker facts retain the original date and have no inferred board timestamps`() {
        savedShareCandidate()
        val day = snapshot.tradingDate
        val source = day.minusDays(7)
        stored = stored!!.copy(asOf = source)
        val context = service.candidateBuyContexts(evening, mapOf(1L to "A1")).values.single()
        for (metric in listOf(FactMetric.PE_RATIO, FactMetric.DIVIDEND_YIELD)) {
            val fact = context.facts.single { it.metric == metric }
            fact.date shouldBe source
            fact.observedAt shouldBe null
            fact.fetchedAt shouldBe null
            context.tradeEvidence.getValue(fact.id).date shouldBe source
        }
        context.attributes["screenAsOf"] shouldBe source.toString()
        context.facts.single { it.metric == FactMetric.CLOSE_TO }.date shouldBe day
        stored = stored!!.copy(asOf = day.minusDays(8))
        service.candidateBuyContexts(evening, mapOf(1L to "A1")).isEmpty() shouldBe true
        stored = stored!!.copy(asOf = day.plusDays(1))
        service.candidateBuyContexts(evening, mapOf(1L to "A1")).isEmpty() shouldBe true
    }

    @Test
    fun `share candidate context includes optional dividend yield evidence`() {
        savedShareCandidate()

        val context = service.candidateBuyContexts(now, mapOf(1L to "A1")).values.single()

        context.facts.single { it.metric == ru.enzolu.invest.domain.digest.FactMetric.DIVIDEND_YIELD }
            .value shouldBe ru.enzolu.invest.domain.digest.FactValue.Decimal(
                7.5.toBigDecimal(), ru.enzolu.invest.domain.digest.FactUnit.PERCENT)
        context.binding.accountRef shouldBe "A1"
        context.facts.all { it.accountRef == "A1" } shouldBe true
        service.reviewCandidates(now, mapOf(1L to "A1"), listOf(context)).isEmpty() shouldBe true
        service.reviewCandidates(now, emptyMap()).isEmpty() shouldBe true
        service.candidateBuyContexts(now, emptyMap()).isEmpty() shouldBe true
        context.facts.single { it.metric == ru.enzolu.invest.domain.digest.FactMetric.CLOSE_TO }.date shouldBe shareDay
        context.tradeEvidence.getValue("F900003").date shouldBe shareDay
        context.tradeEvidence.keys.contains("F900002") shouldBe true
        context.attributes["screenReasons"] shouldBe "PE"
        context.attributes["sectorMedianPe"] shouldBe "5"
        context.attributes["dividendYield"] shouldBe "7.5"
        context.attributes["profitStatus"] shouldBe "UNAVAILABLE"
        context.attributes["fcfStatus"] shouldBe "UNAVAILABLE"
        context.attributes["newsCoverage"] shouldBe "UNAVAILABLE"
    }

    @Test
    fun `newly screened review candidate preserves bounded screen evidence`() {
        val candidate = ScreenCandidate(
            InstrumentUid("ABC"), "ABC", "ABC", "financial", "issuer", false,
            1.toBigDecimal(), 5.toBigDecimal(), 50_000_000.toBigDecimal(),
            0.12.toBigDecimal(), setOf("PE", "LIQUID"), 7.5.toBigDecimal(),
        )
        stored = ShareScreen(
            FinancialObservation.weekOf(now), shareDay, ShareNeed.UNDERWEIGHT,
            1, 1, 1, listOf(candidate),
        )

        val review = service.reviewCandidates(now, mapOf(1L to "A1")).single()

        review.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.PARTIAL
        review.attributes["assetClass"] shouldBe "SHARE"
        review.attributes["screenReasons"] shouldBe "LIQUID,PE"
        review.attributes["pe"] shouldBe "1"
        review.attributes["sectorMedianPe"] shouldBe "5"
        review.attributes["turnover20"] shouldBe "50000000"
        review.attributes["dividendYield"] shouldBe "7.5"
        review.attributes["drawdown"] shouldBe "0.12"
        review.attributes["profitStatus"] shouldBe "UNAVAILABLE"
        review.attributes["fcfStatus"] shouldBe "UNAVAILABLE"
        review.attributes["newsCoverage"] shouldBe "UNAVAILABLE"
        review.attributes["recentVerifiedEventIds"] shouldBe "UNAVAILABLE"
        review.evidence.single().date shouldBe shareDay
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(qualifiedInvestor = false))))
        stored = requireNotNull(stored).copy(candidates = listOf(candidate.copy(qualifiedOnly = true)))
        service.reviewCandidates(now, mapOf(1L to "A1")).isEmpty() shouldBe true
    }

    @Test
    fun `screen evidence ids stay unique across eligible accounts`() {
        val candidate = ScreenCandidate(
            InstrumentUid("uid-private"), "ABC", "ABC", "financial", "issuer", false,
            1.toBigDecimal(), 5.toBigDecimal(), 50_000_000.toBigDecimal(),
            null, setOf("PE"),
        )
        stored = ShareScreen(
            FinancialObservation.weekOf(now), shareDay, ShareNeed.UNDERWEIGHT,
            1, 1, 1, listOf(candidate),
        )
        val dfa = account.copy(id = 2, brokerAccountId = "digital", brokerType = BrokerAccountType.DFA)
        val second = account.copy(id = 3, brokerAccountId = "second")
        val secondSync = AccountSync(second, snapshot.copy(accountId = 3), ConsistencyReport(emptyList(), true), emptyMap(), 0)

        val reviews = serviceForAccounts(screener(false), accountRows = {
            listOf(StoredAccount(account, sync), StoredAccount(dfa, null), StoredAccount(second, secondSync))
        }).reviewCandidates(now, mapOf(1L to "A1", 2L to "A2", 3L to "A3"))

        reviews.size shouldBe 2
        reviews.map { it.accountRef }.toSet() shouldBe setOf("A1", "A3")
        reviews.all { row -> row.evidence.all {
            it.accountRef == row.accountRef && it.instrumentRef == row.instrumentRef
        } } shouldBe true
        reviews.none { it.instrumentRef == "uid-private" } shouldBe true
        reviews.map { it.evidence.single().id }.distinct().size shouldBe 2
    }

    @Test fun `a loss in the issuer period warrants review even if rolling broker profit is positive`() {
        service.report(true)
        jobs.single().run()
        val company = Issuer.YDEX
        replaceShare(company.name, company.isin)
        val index = reviews.indexOfFirst { it.uid.value == "ABC" }
        val row = reviews[index]
        reviews[index] = row.copy(quote = row.quote.copy(ticker = company.name, isin = company.isin))
        weekly = WeeklyFigures(now, listOf(CompanyFigures(row.uid, company.name, company.isin,
            AssetFigures("a", mapOf(Ttm.PROFIT to cash), null))))
        issuerRows = listOf(FinancialObservation(company, now, LocalDate.parse("2026-09-30"),
            mapOf(Indicator.PROFIT to FinancialReading((-1).toBigDecimal(), null))))
        decisions() shouldContain "YDEX · Отложить · убыток в отчёте компании"
        reportReads shouldBe 1
        reviews.none { it.reason != null } shouldBe true
    }

    @Test fun `ambiguous UIDs across weekly screens never transfer reasons to another instrument`() {
        service.report(true)
        jobs.single().run()
        profit(cash)
        val batch = requireNotNull(funds)
        funds = batch.copy(candidates = batch.candidates.map {
            if (it.listing.ticker != "FUND3") it else it.copy(listing = it.listing.copy(uid = InstrumentUid("ABC")))
        })
        val result = decisions()
        result shouldContain "ABC · Отложить · неоднозначный идентификатор"
        result shouldContain "FUND3 · Отложить · неоднозначный идентификатор"
        result shouldContain "${issue.ticker} · Наблюдать"
    }

    @Test fun `manual AI batches only eligible candidates and caches results against current evidence`() {
        val calls = mutableListOf<List<IdeaCase>>()
        val ideas = service(screener(false)) { cases ->
            calls.add(cases)
            cases.mapIndexed { i, item -> IdeaThesis("I${i+1}", IdeaAction.WATCH, item.supports.first(), item.risks.first()) }
        }
        ideas.ai() shouldContain "Нет кандидатов"
        ideas.report(true)
        jobs.removeLast().run()
        ideas.report(false)
        jobs.size shouldBe 0
        repeat(2) { ideas.ai() shouldContain "Запущен" }
        calls.size shouldBe 0
        jobs.single().run()
        jobs.clear()
        calls.single().map { it.kind } shouldBe listOf(IdeaKind.SOVEREIGN_BOND)
        val reply = ideas.ai()
        reply shouldContain "${issue.ticker} · Наблюдать"
        reply shouldContain "Черновик политики"
        reply shouldContain "Риск"
        reply shouldContain "Проверить"
        reply shouldNotContain "ABC"
        repeat(2) { ideas.ai() shouldBe reply }
        jobs.size shouldBe 0
        profit(cash)
        ideas.ai() shouldContain "Запущен"
        jobs.removeLast().run()
        calls.last().map { it.kind } shouldBe listOf(IdeaKind.SHARE, IdeaKind.SOVEREIGN_BOND)
        ideas.ai() shouldContain "ABC · Наблюдать"
        watched.add(Watched(issue.uid, issue.ticker, issue.classCode, issue.isin))
        profit(-cash)
        ideas.ai() shouldContain "Нет кандидатов"
        jobs.size shouldBe 0
        newsCalls shouldBe 1
        financialCalls shouldBe 1
        watched.size shouldBe 1
    }

    @Test fun `foreign evidence duplicate or missing references and provider errors fail closed without retries`() {
        service.report(true)
        jobs.removeLast().run()
        profit(cash)
        val a = IdeaThesis("I1", IdeaAction.DEFER, IdeaSupport.TTM_PROFIT, IdeaRisk.EARNINGS_CYCLE)
        val b = IdeaThesis("I2", IdeaAction.WATCH, IdeaSupport.YIELD_PREMIUM, IdeaRisk.RATE_CHANGE)
        for (invalid in listOf(listOf(a), listOf(a, a), listOf(a.copy(ref = "I3"), b),
                listOf(a.copy(support = b.support), b), listOf(a, b.copy(risk = a.risk)), null)) {
            val ideas = service(screener(false)) { invalid ?: error("private-error") }
            ideas.ai() shouldContain "Запущен"
            jobs.removeLast().run()
            val text = ideas.ai()
            text shouldContain "через час"
            text shouldNotContain "private-error"
            text shouldNotContain "ABC"
            jobs.size shouldBe 0
        }
        val ideas = service(screener(false)) { listOf(b, a) }
        ideas.ai()
        jobs.removeLast().run()
        ideas.ai() shouldContain "ABC · Отложить"
        ideas.ai() shouldContain "${issue.ticker} · Наблюдать"
    }

    @Test fun `fund signals include only verified advantages and a disputed share never reaches AI`() {
        mirrorText = restriction.replace("+10%", "+11%")
        val batches = mutableListOf<List<IdeaCase>>()
        val ideas = service(screener(false)) { cases ->
            batches.add(cases)
            cases.mapIndexed { i, item -> IdeaThesis("I${i + 1}", IdeaAction.DEFER, item.supports.last(), item.risks.last()) }
        }
        ideas.report(true)
        jobs.removeLast().run()
        profit(cash)
        val batch = requireNotNull(funds)
        funds = batch.copy(candidates = batch.candidates.mapIndexed { i, fund ->
            fund.copy(listing = fund.listing.copy(fee = (i + 1).toBigDecimal()), lowerFee = i == 0)
        }, medianFee = 2.toBigDecimal())
        ideas.ai()
        jobs.removeLast().run()
        val inputs = batches.single()
        inputs.map { it.kind } shouldBe listOf(IdeaKind.SOVEREIGN_BOND, IdeaKind.FUND, IdeaKind.FUND, IdeaKind.FUND)
        inputs[1].supports shouldBe setOf(IdeaSupport.LIQUIDITY, IdeaSupport.LOW_FEE)
        inputs[2].supports shouldBe setOf(IdeaSupport.LIQUIDITY)
        val reply = ideas.ai()
        reply shouldContain "FUND3 · Отложить"
        reply shouldNotContain "ABC"
        reply shouldNotContain "Банк"
        jobs.size shouldBe 0
    }
    @Test
    fun `scheduled selection publishes terminal failure without duplicate admission`() {
        fail = true
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(bonds = emptySet(), funds = false))))
        repeat(2) { service.report(true) }
        jobs.size shouldBe 1
        service.lastScreenState() shouldBe "RUNNING"
        reviewScreenStatus() shouldBe WeeklyScreenStatus.RUNNING
        service.lastScreen().completedAt shouldBe null
        jobs.single().run()
        service.lastScreenState() shouldBe "SOURCE_FAILED"
        reviewScreenStatus() shouldBe WeeklyScreenStatus.FAILED
        service.lastScreen().nextEligibleAt shouldBe now.plusSeconds(3600)
        service.lastScreen().detail shouldNotContain "private-error"
        val failed = service.report(false)
        failed shouldContain "акции"
        failed shouldContain "17.12.2026 13:00 МСК"
        failed shouldContain "/ideas screen"
        failed shouldNotContain "private-error"
        jobs.size shouldBe 1
        service.lastScreenState() shouldBe "SOURCE_FAILED"
        stored shouldBe null
    }

    @Test
    fun `missing share history is retryable without consuming slots or immediately repeating the lookup`() {
        shareSessions = 19
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(bonds = emptySet(), funds = false))))
        service.report(true)
        jobs.single().run()

        service.lastScreenState() shouldBe "SOURCE_FAILED"
        stored shouldBe null
        service.report(false) shouldContain "20 сессий"
        service.report(true) shouldContain "17.12.2026 13:00 МСК"
        jobs.size shouldBe 1
        requests shouldBe 1
    }

    @Test
    fun `isolated share failure preserves remaining category slots`() {
        fail = true
        service.report(true)
        jobs.single().run()
        stored shouldBe null
        (bonds != null) shouldBe true
        (funds != null) shouldBe true
        service.lastScreenState() shouldBe "PARTIAL"
        reviewScreenStatus() shouldBe WeeklyScreenStatus.PARTIAL
        service.lastScreen().category?.name shouldBe "SHARES"
        service.lastScreen().selected shouldBe bonds!!.candidates.size + funds!!.candidates.size
        (service.lastScreen().selected < policy.universe.maxNewCandidatesPerWeek) shouldBe true
        watched.size shouldBe 0
    }
    @Test
    fun `sandbox and inactive snapshots are irrelevant but every active real account must be fresh`() {
        val secondary = account.copy(id = 2, brokerAccountId = "second")
        val rows = mutableListOf(StoredAccount(account, sync), StoredAccount(secondary, null))
        val ideas = serviceForAccounts(screener(false)) { rows }
        ideas.report(true)
        ideas.lastScreenState() shouldBe "INPUT_INCOMPLETE"
        jobs.size shouldBe 0

        rows[1] = StoredAccount(secondary.copy(active = false), null)
        rows += StoredAccount(account.copy(id = 3, kind = AccountKind.SANDBOX_SHADOW), null)
        rows += StoredAccount(account.copy(id = 4, kind = AccountKind.SANDBOX_AUTO), null)
        ideas.report(true)
        ideas.lastScreenState() shouldBe "RUNNING"
        jobs.size shouldBe 1
    }

    @Test
    fun `skipped inputs and market closures are visible without enqueuing a worker`() {
        view = view.copy(overridesErrors = listOf("expired"))
        service.report(true) shouldContain "instrument-overrides.yaml"
        service.lastScreenState() shouldBe "INPUT_INCOMPLETE"
        reviewScreenStatus() shouldBe WeeklyScreenStatus.INPUT_INCOMPLETE
        view = view.copy(overridesErrors = emptyList(),
            load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(shares = "none", bonds = emptySet(), funds = false))))
        val unneeded = service.report(true)
        unneeded shouldContain "не требуется"
        unneeded shouldNotContain "/ideas screen"
        service.lastScreenState() shouldBe "NO_NEED"
        reviewScreenStatus() shouldBe WeeklyScreenStatus.NO_NEED
        view = view.copy(load = PolicyLoad.Loaded(policy))
        val holiday = Instant.parse("2026-12-19T10:00:00Z")
        sync = sync.copy(snapshot = snapshot.copy(takenAt = holiday.minusSeconds(86400),
            tradingDate = LocalDate.parse("2026-12-18")))
        val weekend = serviceForAccounts(screener(false), screenClock = Clock.fixed(holiday, ZoneOffset.UTC)) {
            listOf(StoredAccount(account, sync), StoredAccount(account.copy(id = 2, kind = AccountKind.SANDBOX_SHADOW), null))
        }
        val closed = weekend.report(true)
        closed shouldContain "21.12.2026"
        closed shouldContain "/ideas screen"
        weekend.lastScreenState() shouldBe "MARKET_CLOSED"
        weekend.lastScreen().detail shouldContain "торговый день 21.12.2026"
        weekend.lastScreen().detail shouldNotContain "00:00"
        jobs.size shouldBe 0
    }

    @Test
    fun `a successful empty screen is distinct from source failure`() {
        view = view.copy(load = PolicyLoad.Loaded(policy.copy(universe = policy.universe.copy(
            bonds = emptySet(), funds = false, exclude = setOf("ABC", "DEF", "GHI")))))
        service.report(true)
        jobs.single().run()
        service.lastScreenState() shouldBe "EMPTY"
        stored!!.candidates.size shouldBe 0
        service.lastScreen().nextEligibleAt shouldBe null
        val empty = service.report(false)
        empty shouldContain "До следующего недельного отбора"
        empty shouldNotContain "/ideas screen"
        empty shouldNotContain "Не удалось"
        requests shouldBe 1
        jobs.size shouldBe 1
    }
}
