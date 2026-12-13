package ru.enzolu.invest.digest.facts

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.CurveTenor
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.FxQuote
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.KeyRateView
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.analysis.PolicyView
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.analysis.Returns
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.InMemoryInstruments
import ru.enzolu.invest.digest.collect.InMemoryOperations
import ru.enzolu.invest.digest.collect.InMemorySnapshots
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.digest.collect.inMemoryMarketStore
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicyParser
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.digest.MarketGap
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

class StoredFactSheetTest {
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val today = LocalDate.parse("2026-12-08")
    private val rub = CurrencyCode.RUB
    private val usd = CurrencyCode.USD
    private val share = InstrumentUid("uid-share")
    private val otherShare = InstrumentUid("uid-other-share")
    private val loadedPolicy = policy().copy(status = PolicyStatus.APPROVED)

    private fun money(amount: String, currency: CurrencyCode = rub) = Money.of(amount, currency)

    private fun policy(): InvestmentPolicy {
        val yaml = Files.readString(Path.of("../config/policy.yaml"))
        return (PolicyParser.parse(yaml) as PolicyLoad.Loaded).policy
    }

    private fun account(id: Long, type: BrokerAccountType = BrokerAccountType.BROKERAGE, active: Boolean = true) =
        Account(id, "broker-account-$id", AccountKind.REAL, "Account $id", active, type)

    private fun instrument(uid: InstrumentUid, ticker: String = "SAME") = Instrument(
        uid, "FIGI-$uid", ticker, "TQBR", null, InstrumentType.SHARE, "Name $uid", null, 1, rub, null,
        emptySet(), null, now,
    )

    private fun position(
        uid: InstrumentUid = share,
        quantity: String = "5",
        value: String = "1000",
        marketCurrency: CurrencyCode = rub,
        accrued: Money? = null,
        price: Money? = money("200", marketCurrency),
    ) = Position(uid, BigDecimal(quantity), money(value, marketCurrency), price, null, accrued, null)

    private fun snapshot(
        id: Long,
        date: LocalDate = today,
        total: Money = money("1050"),
        cash: Money = money("50"),
        positions: List<Position> = listOf(position()),
        takenAt: Instant = now,
    ) = PortfolioSnapshot(id, date, takenAt, total, cash, positions)

    private fun sync(
        account: Account,
        snapshot: PortfolioSnapshot,
        instruments: Map<InstrumentUid, Instrument> = mapOf(share to instrument(share)),
    ) = AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, instruments), instruments, 0)

    private fun emptyMarket(at: Instant = now) = MarketSnapshot(
        at, MarketDataSync.INDICES.map { IndexQuote(it, null, Freshness.NO_DATA) }, null, emptyList(), null, emptyList(),
    )

    private fun analyzed(
        sync: AccountSync,
        policyLoad: PolicyLoad,
        overridesLoad: OverridesLoad,
        cashValued: Boolean = true,
        unvalued: List<InstrumentUid> = emptyList(),
    ) = AccountAnalysis(
        sync = sync,
        positions = emptyList(),
        allocation = null,
        fxDate = null,
        incomeTotal = emptyIncome(),
        incomeYear = emptyIncome(),
        realized = RealizedReport(money("0"), emptyList(), emptyList()),
        returns = Returns(null, null, null),
        events = emptyList(),
        rateSensitivity = RateSensitivity(money("0"), emptyMap(), emptyList()),
        cashCost = null,
        policy = if (sync.account.brokerType in setOf(BrokerAccountType.BROKERAGE, BrokerAccountType.IIS) && sync.snapshot.positions.isNotEmpty()) {
            PolicyView(
                load = policyLoad,
                overridesErrors = (overridesLoad as? OverridesLoad.Invalid)?.errors.orEmpty(),
                deviations = emptyList(),
                factorExposure = emptyMap(),
                commission = null,
                benchmark = null,
                unvalued = unvalued,
                cashValued = cashValued,
            )
        } else null,
    )

    private fun emptyIncome() = CashFlowSummary(
        money("0"), money("0"), money("0"), money("0"), money("0"), money("0"), money("0"), money("0"), 0,
    )

    private data class LoadCounts(var policy: Int = 0, var overrides: Int = 0)

    private fun source(
        storedAccounts: List<StoredAccount>,
        market: MarketSnapshot = emptyMarket(),
        policyLoad: PolicyLoad = PolicyLoad.Loaded(loadedPolicy),
        overridesLoad: OverridesLoad = OverridesLoad.Loaded(emptyMap()),
        counts: LoadCounts = LoadCounts(),
        analysisOptions: Map<Long, Pair<Boolean, List<InstrumentUid>>> = emptyMap(),
        realAnalysis: PortfolioAnalysis? = null,
    ) = StoredFactSheet(
        stored = { storedAccounts },
        analyze = { sync, loaded, overrides, at ->
            val (cashValued, unvalued) = analysisOptions[sync.account.id] ?: (true to emptyList())
            realAnalysis?.analyze(sync, loaded, overrides, at) ?: analyzed(sync, loaded, overrides, cashValued, unvalued)
        },
        market = { market },
        policy = PolicySource { counts.policy++; policyLoad },
        overrides = OverridesSource { counts.overrides++; overridesLoad },
    )

    private fun stored(account: Account, snapshot: PortfolioSnapshot?, instruments: Map<InstrumentUid, Instrument>? = null) =
        StoredAccount(account, snapshot?.let { storedSnapshot ->
            sync(account, storedSnapshot, instruments ?: storedSnapshot.positions.associate { it.instrumentUid to instrument(it.instrumentUid) })
        })

    @Test
    fun `stale or missing snapshots block commentary without claiming there are no holdings`() {
        val stale = stored(account(1), snapshot(1, date = today.minusDays(1)), mapOf(share to instrument(share)))
        for (row in listOf(stale, stored(account(2), null))) {
            val input = source(listOf(row)).build(now)
            input.sheet.commentaryAllowed shouldBe false
            input.sheet.issues.contains(InputIssue.NO_CURRENT_HOLDINGS) shouldBe false
        }
    }

    @Test
    fun `stale and missing accounts keep their own warnings and block commentary`() {
        val current = account(1)
        val stale = account(2)
        val missing = account(3)
        val input = source(
            listOf(
                stored(current, snapshot(1), mapOf(share to instrument(share))),
                stored(stale, snapshot(2, date = today.minusDays(1)), mapOf(share to instrument(share))),
                stored(missing, null),
            ),
        ).build(now)

        input.sheet.date shouldBe today
        input.sheet.accounts.map { it.snapshotDate } shouldContainExactly listOf(today, today.minusDays(1), null)
        input.sheet.accounts.map { it.issues } shouldContainExactly listOf(
            emptySet(), setOf(InputIssue.STALE_PORTFOLIO), setOf(InputIssue.MISSING_PORTFOLIO),
        )
        input.sheet.commentaryAllowed shouldBe false
    }

    @Test
    fun `sorting is stable across account and holding order and shared ticker is not shared identity`() {
        val firstInstrument = instrument(share)
        val secondInstrument = instrument(otherShare)
        val firstSync = sync(
            account(1), snapshot(1, positions = listOf(position(share), position(otherShare, value = "200"))),
            mapOf(share to firstInstrument, otherShare to secondInstrument),
        )
        val secondSync = sync(
            account(2), snapshot(2, positions = listOf(position(otherShare, value = "200"))),
            mapOf(otherShare to secondInstrument),
        )
        val reversedFirstSync = sync(
            account(1), snapshot(1, positions = listOf(position(otherShare, value = "200"), position(share))),
            mapOf(otherShare to secondInstrument, share to firstInstrument),
        )
        val forward = listOf(StoredAccount(firstSync.account, firstSync), StoredAccount(secondSync.account, secondSync))
        val reversed = listOf(StoredAccount(secondSync.account, secondSync), StoredAccount(reversedFirstSync.account, reversedFirstSync))

        val first = source(forward).build(now).sheet
        val second = source(reversed).build(now).sheet

        first shouldBe second
        first.accounts.map { it.ref } shouldContainExactly listOf("A1", "A2")
        first.instruments.map { it.ref } shouldContainExactly listOf("I1", "I2")
        first.facts.map { it.id } shouldContainExactly (1..first.facts.size).map { "F$it" }
        first.instruments.map { it.code } shouldContainExactly listOf("SAME", "SAME")
    }

    @Test
    fun `DFA unresolved holding has no model instrument ref and does not count as critical`() {
        val dfa = account(2, BrokerAccountType.DFA)
        val unknown = InstrumentUid("unknown-dfa-uid")
        val dfaSync = sync(dfa, snapshot(2, positions = listOf(position(unknown))), emptyMap())
        val knownSync = sync(account(1), snapshot(1), mapOf(share to instrument(share)))

        val sheet = source(
            listOf(StoredAccount(dfa, dfaSync), StoredAccount(knownSync.account, knownSync)),
        ).build(now).sheet

        val dfaEntry = sheet.accounts.single { it.type == BrokerAccountType.DFA }
        dfaEntry.holdings.single().instrumentRef shouldBe null
        dfaEntry.holdings.single().label shouldBe "ЦФА"
        dfaEntry.factIds shouldBe emptyList()
        dfaEntry.holdings.single().factIds shouldBe emptyList()
        sheet.instruments.map { it.ref } shouldBe listOf("I1")
        sheet.commentaryAllowed shouldBe true
    }

    @Test
    fun `stale empty brokerage still blocks current commentary`() {
        val staleEmpty = snapshot(2, date = today.minusDays(1), total = money("0"), cash = money("0"), positions = emptyList())
        val current = sync(account(1), snapshot(1))

        val sheet = source(listOf(
            StoredAccount(current.account, current), stored(account(2), staleEmpty),
        )).build(now).sheet

        sheet.accounts.single { it.ref == "A2" }.issues shouldBe setOf(InputIssue.STALE_PORTFOLIO)
        sheet.commentaryAllowed shouldBe false
    }

    @Test
    fun `future portfolio snapshot is not shown as current evidence`() {
        val current = sync(account(1), snapshot(1, date = today.plusDays(1), takenAt = now.plusSeconds(3600)))

        val sheet = source(listOf(StoredAccount(current.account, current))).build(now).sheet

        sheet.accounts.single().snapshotDate shouldBe null
        sheet.accounts.single().issues shouldBe setOf(InputIssue.FUTURE_PORTFOLIO)
        sheet.facts.filter { it.accountRef == "A1" } shouldBe emptyList()
        sheet.commentaryAllowed shouldBe false
    }

    @Test
    fun `invalid overrides block commentary but missing optional overrides do not`() {
        val sync = sync(account(1), snapshot(1))
        val stored = listOf(StoredAccount(sync.account, sync))
        val absentOverrides = OverridesLoad.Loaded(emptyMap())
        val invalidOverrides = OverridesLoad.Invalid(listOf("unknown-key"))

        source(stored, overridesLoad = absentOverrides).build(now).sheet.commentaryAllowed shouldBe true
        val invalid = source(stored, overridesLoad = invalidOverrides).build(now).sheet
        invalid.commentaryAllowed shouldBe false
        invalid.issues shouldBe setOf(InputIssue.INVALID_OVERRIDES, InputIssue.NO_MARKET_OBSERVATION)
    }

    @Test
    fun `unvalued cash blocks commentary rather than becoming zero`() {
        val sync = sync(account(1), snapshot(1, cash = money("50", usd)))
        val input = source(
            listOf(StoredAccount(sync.account, sync)),
            analysisOptions = mapOf(1L to (false to emptyList())),
        ).build(now)

        input.sheet.commentaryAllowed shouldBe false
        input.analyses.getValue("A1").policy!!.cashValued shouldBe false
        (input.sheet.facts.single { it.metric == FactMetric.CASH }.value as FactValue.Decimal).let {
            it.amount.compareTo(BigDecimal("50")) shouldBe 0
            it.currency shouldBe usd
        }
    }

    @Test
    fun `unobserved snapshot aggregates are excluded independently while observed zero is shown`() {
        val cases = listOf(
            snapshot(1, total = money("0")).copy(totalValueObserved = false) to FactMetric.CASH,
            snapshot(1, total = money("1000"), cash = money("0")).copy(cashObserved = false) to FactMetric.TOTAL,
        )
        cases.forEach { (snapshot, observed) ->
            val input = source(listOf(stored(account(1), snapshot))).build(now)

            input.sheet.facts.filter { it.metric in setOf(FactMetric.TOTAL, FactMetric.CASH) }
                .map { it.metric } shouldBe listOf(observed)
            input.modelRequest() shouldBe null
        }

        val observedZero = snapshot(1, total = money("1000"), cash = money("0"))
        val input = source(listOf(stored(account(1), observedZero))).build(now)
        val cash = input.modelRequest()!!.facts.single { it.metric == FactMetric.CASH }.value as FactValue.Decimal
        cash.amount.signum() shouldBe 0
    }

    @Test
    fun `digest skips share deviations only when valuation inputs are incomplete`() {
        val analysis = PortfolioAnalysis(
            inMemoryMarketStore(), InMemoryOperations(), InMemorySnapshots(), InMemoryInstruments(),
            Clock.fixed(now, ZoneOffset.UTC), PolicySource { PolicyLoad.Loaded(loadedPolicy) },
            OverridesSource { OverridesLoad.Loaded(emptyMap()) },
        )
        val observedZero = snapshot(1, total = money("1000"), cash = money("0"))
        fun render(snapshot: PortfolioSnapshot): String {
            val input = source(listOf(stored(account(1), snapshot)), realAnalysis = analysis).build(now)
            return DailyDigestRenderer().render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))
                .joinToString("\n")
        }

        val completeHtml = render(observedZero)
        completeHtml shouldContain "Доля денег"
        completeHtml shouldContain "Доля класса"
        completeHtml shouldNotContain "Проверки неполные"

        val missingCash = observedZero.copy(cashObserved = false)
        render(missingCash) shouldContain "деньги: нет данных"
        listOf(
            missingCash,
            observedZero.copy(cash = money("50", usd)),
            observedZero.copy(positions = listOf(position(price = null))),
            observedZero.copy(positions = listOf(position(), position(InstrumentUid("foreign"), marketCurrency = usd))),
        ).forEach { incomplete ->
            val html = render(incomplete)
            html shouldContain "Проверки неполные"
            html shouldNotContain "Доля денег"
            html shouldNotContain "Доля класса"
            html shouldNotContain "жёсткий лимит"
            html shouldContain "SAME: ликвидность"
        }
    }

    @Test
    fun `digest does not report drawdown from an unobserved total`() {
        val history = InMemorySnapshots().apply {
            save(snapshot(1, date = today.minusDays(1), total = money("2000"), takenAt = now.minusSeconds(86_400)))
        }
        val analysis = PortfolioAnalysis(
            inMemoryMarketStore(), InMemoryOperations(), history, InMemoryInstruments(),
            Clock.fixed(now, ZoneOffset.UTC), PolicySource { PolicyLoad.Loaded(loadedPolicy) },
            OverridesSource { OverridesLoad.Loaded(emptyMap()) },
        )
        fun render(snapshot: PortfolioSnapshot): String {
            val input = source(listOf(stored(account(1), snapshot)), realAnalysis = analysis).build(now)
            return DailyDigestRenderer().render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))
                .joinToString("\n")
        }

        render(snapshot(1)) shouldContain "Просадка"
        val html = render(snapshot(1, total = money("0")).copy(totalValueObserved = false))
        html shouldNotContain "Просадка"
        html shouldContain "Проверки неполные"
        html shouldContain "Доля класса"
    }

    @Test
    fun `same day legacy amounts are neither rendered nor sent to model until refreshed`() {
        val legacy = snapshot(1).copy(totalValueObserved = false, cashObserved = false)
        val input = source(listOf(stored(account(1), legacy))).build(now)

        input.sheet.facts.none { it.metric in setOf(FactMetric.TOTAL, FactMetric.CASH) } shouldBe true
        input.modelRequest() shouldBe null
        val html = DailyDigestRenderer().render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DATA_OR_POLICY)).joinToString("\n")
        html shouldContain "Всего: нет данных · деньги: нет данных"
        html shouldNotContain "1 050,00 ₽"
    }

    @Test
    fun `mixed currencies with complete valuation do not block when total check is skipped`() {
        val mixed = snapshot(1, cash = money("50", usd))
        val current = sync(account(1), mixed)

        current.consistency.totalChecked shouldBe false
        current.consistency.ok shouldBe true
        source(listOf(StoredAccount(current.account, current))).build(now).sheet.commentaryAllowed shouldBe true
    }

    @Test
    fun `no current eligible instrument records issue and blocks commentary`() {
        val current = sync(account(1), snapshot(1, total = money("50"), positions = emptyList()))

        val sheet = source(listOf(StoredAccount(current.account, current))).build(now).sheet

        sheet.issues.contains(InputIssue.NO_CURRENT_HOLDINGS) shouldBe true
        sheet.commentaryAllowed shouldBe false
    }

    @Test
    fun `portfolio facts preserve money quantity and snapshot provenance`() {
        val current = sync(account(1), snapshot(1))

        val facts = source(listOf(StoredAccount(current.account, current))).build(now).sheet.facts
        val total = facts.single { it.metric == FactMetric.TOTAL }
        val cash = facts.single { it.metric == FactMetric.CASH }
        val quantity = facts.single { it.metric == FactMetric.QUANTITY }

        (total.value as FactValue.Decimal).amount.compareTo(BigDecimal("1050")) shouldBe 0
        (cash.value as FactValue.Decimal).amount.compareTo(BigDecimal("50")) shouldBe 0
        (quantity.value as FactValue.Decimal).let {
            it.amount.compareTo(BigDecimal("5")) shouldBe 0
            it.unit shouldBe FactUnit.PIECES
        }
        listOf(total, cash, quantity).all { it.date == today && it.observedAt == now && it.fetchedAt == null } shouldBe true
        facts.none { it.priceBasis != null } shouldBe true
    }

    @Test
    fun `nonzero unresolved holding is visible but blocks commentary`() {
        val unknown = InstrumentUid("missing-uid")
        val current = sync(account(1), snapshot(1, positions = listOf(position(unknown))), emptyMap())

        val sheet = source(listOf(StoredAccount(current.account, current))).build(now).sheet

        sheet.accounts.single().issues shouldBe setOf(InputIssue.UNRESOLVED_HOLDING, InputIssue.CONSISTENCY)
        sheet.accounts.single().holdings.single().instrumentRef shouldBe null
        sheet.accounts.single().holdings.single().label shouldBe "Инструмент не найден в справочнике T-Invest"
        sheet.instruments shouldBe emptyList()
        sheet.commentaryAllowed shouldBe false
    }

    @Test
    fun `unresolved zero row does not block commentary through real policy analysis`() {
        val unknown = InstrumentUid("zero-missing-uid")
        val zero = position(unknown, "0", "0", price = null)
        val snapshot = snapshot(1, positions = listOf(position(), zero))
        val current = sync(account(1), snapshot)
        val analysis = PortfolioAnalysis(
            inMemoryMarketStore(), InMemoryOperations(), InMemorySnapshots(), InMemoryInstruments(),
            Clock.fixed(now, ZoneOffset.UTC), PolicySource { PolicyLoad.Loaded(loadedPolicy) },
            OverridesSource { OverridesLoad.Loaded(emptyMap()) },
        )

        val input = source(listOf(StoredAccount(current.account, current)), realAnalysis = analysis).build(now)

        analysis.analyze(current).policy!!.unvalued shouldBe listOf(unknown) // Legacy report still sees the row.
        input.sheet.accounts.single().issues shouldBe emptySet()
        (input.modelRequest() != null) shouldBe true
        val rendered = DailyDigestRenderer().render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED))
        rendered.joinToString("\n") shouldNotContain "Проверки неполные"

        listOf(zero.copy(marketValue = money("2")), zero.copy(accruedInterest = money("2"))).forEach { material ->
            val withMaterial = snapshot.copy(totalValue = money("1052"), positions = listOf(position(), material))
            val sync = sync(account(1), withMaterial)
            val digest = source(listOf(StoredAccount(sync.account, sync)), realAnalysis = analysis).build(now)

            digest.sheet.accounts.single().issues.contains(InputIssue.PARTIAL_POLICY) shouldBe true
            digest.modelRequest() shouldBe null
        }
    }

    @Test
    fun `nonzero holding without current price is reported`() {
        val current = sync(account(1), snapshot(1, positions = listOf(position(price = null))))

        val input = source(listOf(StoredAccount(current.account, current))).build(now)

        input.sheet.accounts.single().issues.contains(InputIssue.MISSING_HOLDING_PRICE) shouldBe true
        input.modelRequest() shouldBe null
        input.sheet.facts.none { it.metric == FactMetric.MARKET_VALUE } shouldBe true
        val html = DailyDigestRenderer().render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DATA_OR_POLICY)).joinToString("\n")
        html shouldContain "5 шт · стоимость: нет данных"
        html shouldNotContain "1 000,00 ₽"
    }

    @Test
    fun `missing policy blocks commentary`() {
        val current = sync(account(1), snapshot(1))

        val sheet = source(
            listOf(StoredAccount(current.account, current)),
            policyLoad = PolicyLoad.Missing("not exposed"),
        ).build(now).sheet

        sheet.issues.contains(InputIssue.MISSING_POLICY) shouldBe true
        sheet.commentaryAllowed shouldBe false
    }

    @Test
    fun `missing market observations leave portfolio facts available`() {
        val current = sync(account(1), snapshot(1))
        val available = IndexQuote(
            MarketDataSync.INDICES.single { it.secid == "IMOEX" },
            InstrumentStats(today, BigDecimal("2700"), null, null, null, null, null),
            Freshness.FRESH,
        )
        val market = emptyMarket().copy(indices = emptyMarket().indices.map {
            if (it.series.secid == "IMOEX") available else it
        })

        val sheet = source(listOf(StoredAccount(current.account, current)), market = market).build(now).sheet

        sheet.facts.any { it.metric == FactMetric.TOTAL && it.accountRef == "A1" } shouldBe true
        sheet.facts.any { it.metric == FactMetric.INDEX_CLOSE && it.dimension == "IMOEX" } shouldBe true
        sheet.marketGaps.any { it.metric == FactMetric.KEY_RATE && it.issue == InputIssue.NO_MARKET_OBSERVATION } shouldBe true
    }

    @Test
    fun `clean value and accrued interest retain independent currencies`() {
        val current = sync(
            account(1),
            snapshot(1, positions = listOf(position(value = "1000", accrued = money("3", usd)))),
        )

        val input = source(listOf(StoredAccount(current.account, current))).build(now)

        // Position products are visible, but without their stored per-unit inputs they cannot be cited.
        input.sheet.facts.none { it.metric in setOf(FactMetric.MARKET_VALUE, FactMetric.ACCRUED) } shouldBe true
        input.modelRequest()!!.facts.none { it.metric in setOf(FactMetric.MARKET_VALUE, FactMetric.ACCRUED) } shouldBe true
        val html = DailyDigestRenderer().render(input, DigestRole.OFFICIAL, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")
        html shouldContain "1 000,00 ₽ · НКД 3,00 $"
    }

    @Test
    fun `future market observations are gaps and never become facts`() {
        val current = sync(account(1), snapshot(1))
        val futureIndex = IndexQuote(
            MarketDataSync.INDICES.single { it.secid == "IMOEX" },
            InstrumentStats(today.plusDays(1), BigDecimal("2800"), null, null, null, null, null),
            Freshness.FRESH,
        )
        val futureMarket = emptyMarket().copy(indices = emptyMarket().indices.map {
            if (it.series.secid == "IMOEX") futureIndex else it
        }, curveDate = today.plusDays(1), curve = listOf(CurveTenor(BigDecimal("1"), BigDecimal("15"), null)))

        val sheet = source(listOf(StoredAccount(current.account, current)), market = futureMarket).build(now).sheet

        sheet.facts.any { it.metric == FactMetric.INDEX_CLOSE && it.dimension == "IMOEX" } shouldBe false
        sheet.marketGaps.contains(MarketGap(FactMetric.INDEX_CLOSE, "IMOEX", InputIssue.FUTURE_MARKET_OBSERVATION)) shouldBe true
        sheet.marketGaps.contains(MarketGap(FactMetric.CURVE_YIELD, "1", InputIssue.FUTURE_MARKET_OBSERVATION)) shouldBe true
    }

    @Test
    fun `key rate fact uses its stored effective date`() {
        val current = sync(account(1), snapshot(1))
        val market = emptyMarket().copy(
            keyRate = KeyRateView(BigDecimal("16"), LocalDate.parse("2026-10-01"), BigDecimal("15"), asOf = LocalDate.parse("2026-12-07")),
        )

        val sheet = source(listOf(StoredAccount(current.account, current)), market = market).build(now).sheet
        val keyRate = sheet.facts.single { it.metric == FactMetric.KEY_RATE }
        keyRate.date shouldBe LocalDate.parse("2026-12-07")
        (keyRate.value as FactValue.Decimal).amount shouldBe BigDecimal("16")
    }

    @Test
    fun `policy and overrides are each loaded once per build`() {
        val current = sync(account(1), snapshot(1))
        val counts = LoadCounts()

        source(listOf(StoredAccount(current.account, current)), counts = counts).build(now)

        counts.policy shouldBe 1
        counts.overrides shouldBe 1
    }
}
