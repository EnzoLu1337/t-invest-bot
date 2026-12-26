package ru.enzolu.invest.digest.facts

import io.kotest.assertions.throwables.shouldThrow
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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.corporate.RevisionKind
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
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.digest.corporate.CorporateUniverse
import ru.enzolu.invest.digest.render.CorporateRenderer
import ru.enzolu.invest.digest.render.DailyDigestRenderer
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.digest.run.RunReply
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.digest.decision.assessTrades
import ru.enzolu.invest.digest.decision.hasSellEvidence
import ru.enzolu.invest.digest.decision.heldValuation
import ru.enzolu.invest.digest.decision.CandidateBuyContext
import ru.enzolu.invest.digest.decision.bondQuote
import ru.enzolu.invest.digest.decision.loadSessions
import ru.enzolu.invest.digest.decision.loadDividendSignals
import ru.enzolu.invest.domain.digest.TradeIdea
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.digest.SendOutcome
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
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.ConsensusForecast
import ru.enzolu.invest.domain.port.FundamentalSample
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.CandidateBuyBinding
import ru.enzolu.invest.domain.port.CandidatePromotionEvidence
import ru.enzolu.invest.analytics.policy.TradeEvidence
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

class StoredFactSheetTest {
    private val now = Instant.parse("2026-12-08T16:15:00Z")
    private val today = LocalDate.parse("2026-12-08")

    private fun ru.enzolu.invest.domain.digest.DecisionRequest.withoutCorporateContext() =
        copy(context = context.copy(corporateEvents = emptyList()))
    private val rub = CurrencyCode.RUB
    private val usd = CurrencyCode.USD
    private val share = InstrumentUid("uid-share")
    private val otherShare = InstrumentUid("uid-other-share")
    private val loadedPolicy = policy().copy(status = PolicyStatus.APPROVED)

    private fun money(amount: String, currency: CurrencyCode = rub) = Money.of(amount, currency)

    private fun policy(): InvestmentPolicy {
        val yaml = Files.readString(Path.of("../config/policy.example.yaml"))
        return (PolicyParser.parse(yaml) as PolicyLoad.Loaded).policy
    }

    private fun account(id: Long, type: BrokerAccountType = BrokerAccountType.BROKERAGE, active: Boolean = true) =
        Account(id, "broker-account-$id", AccountKind.REAL, "Account $id", active, type)

    private fun instrument(uid: InstrumentUid, ticker: String = "SAME") = Instrument(
        uid, "FIGI-$uid", ticker, "TQBR", null, InstrumentType.SHARE, "Name $uid", null, 1, rub, null,
        emptySet(), null, now,
    )

    private fun corporateShare(uid: InstrumentUid, ticker: String) =
        instrument(uid, ticker).copy(shareType = ShareType.COMMON)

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
    ) = PortfolioSnapshot(id, date, takenAt, total, cash, positions, operationsSynced = true)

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
        corporateCalendar: CorporateCalendar? = null,
        fundamentalsHistory: FundamentalsHistory? = null,
    ) = StoredFactSheet(
        stored = { storedAccounts },
        instrumentActions = realAnalysis?.instrumentActions ?: ru.enzolu.invest.digest.analysis.InstrumentActionsSource {
            ru.enzolu.invest.analytics.portfolio.InstrumentActions(emptyList())
        },
        analyze = { sync, loaded, overrides, at, actions ->
            val (cashValued, unvalued) = analysisOptions[sync.account.id] ?: (true to emptyList())
            realAnalysis?.analyzeForDigest(sync, loaded, overrides, at, actions) ?: analyzed(sync, loaded, overrides, cashValued, unvalued)
        },
        market = { market },
        policy = PolicySource { counts.policy++; policyLoad },
        overrides = OverridesSource { counts.overrides++; overridesLoad },
        corporateCalendar = corporateCalendar,
        fundamentals = fundamentalsHistory,
    )

    private fun stored(account: Account, snapshot: PortfolioSnapshot?, instruments: Map<InstrumentUid, Instrument>? = null) =
        StoredAccount(account, snapshot?.let { storedSnapshot ->
            sync(account, storedSnapshot, instruments ?: storedSnapshot.positions.associate { it.instrumentUid to instrument(it.instrumentUid) })
        })

    private val history = InMemorySnapshots()
    private val ledger = InMemoryOperations()
    private val marketStore = inMemoryMarketStore()
    private val yesterday = today.minusDays(1)
    private val previous = snapshot(1, yesterday, total = money("900"), cash = money("50"),
        positions = listOf(position(value = "850", price = money("170"))), takenAt = now.minusSeconds(86400))

    private fun analyticalSource(
        accounts: List<StoredAccount>, corporate: CorporateCalendar? = null,
        actions: List<ru.enzolu.invest.analytics.portfolio.InstrumentAction> = emptyList(),
    ): StoredFactSheet {
        val analysis = PortfolioAnalysis(marketStore, ledger, history, InMemoryInstruments(), Clock.fixed(now, ZoneOffset.UTC),
            PolicySource { PolicyLoad.Loaded(loadedPolicy) }, OverridesSource { OverridesLoad.Loaded(emptyMap()) },
            instrumentActions = { ru.enzolu.invest.analytics.portfolio.InstrumentActions(actions) })
        return source(accounts, realAnalysis = analysis, corporateCalendar = corporate)
    }

    private fun analytical(current: PortfolioSnapshot = snapshot(1), instruments: Map<InstrumentUid, Instrument>? = null): DigestInput =
        analyticalSource(listOf(stored(account(1), current, instruments))).build(now)

    @Test
    fun `weekly screen diagnostics stay local and clear on replacement`() {
        val source = analytical()
        val withMessage = source.withReviewCandidates(emptyList(), "synthetic-local-only")
        withMessage.weeklyScreenMessage shouldBe "synthetic-local-only"
        withMessage.modelRequest(includeScreenedCandidates = true) shouldBe source.modelRequest(includeScreenedCandidates = true)
        withMessage.withReviewCandidates(emptyList()).weeklyScreenMessage shouldBe null
    }

    @Test
    fun `trades use only eligible same-account facts and one invalid item cannot reserve cash`() {
        marketStore.bars.saveAll(listOf("SAME", "SECOND").map {
            DailyBar(it, "TQBR", today, BigDecimal("200"), QuoteUnit.CURRENCY, null)
        })
        val stock = corporateShare(share, "SAME").copy(lot = 2)
        val current = snapshot(1, total = money("2050"), positions = listOf(
            position().copy(averagePrice = money("100")), position(otherShare),
        ))
        val base = analytical(current, mapOf(share to stock, otherShare to instrument(otherShare, "SECOND")))
        val index = ru.enzolu.invest.domain.digest.Fact("F900", FactMetric.INDEX_CLOSE,
            FactValue.Decimal(BigDecimal("4000"), ru.enzolu.invest.domain.digest.FactUnit.POINTS),
            ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, today, dimension = "MCFTR")
        val input = base.copy(sheet = base.sheet.copy(facts = base.sheet.facts + index))
        val request = requireNotNull(input.modelRequest())
        fun idea(uid: InstrumentUid): TradeIdea {
            val ref = input.instrumentUids.entries.single { it.value == uid }.key
            val fact = request.facts.first { it.metric == FactMetric.LIMIT_EXCESS && it.instrumentRef == ref }
            val reason = EvidenceStatement("Лимит превышен [${fact.id}]", listOf(fact.id))
            return TradeIdea("A1", ref, ru.enzolu.invest.domain.policy.TradeSide.SELL, 3, BigDecimal("1300"),
                ru.enzolu.invest.domain.policy.Confidence.HIGH, today.plusDays(2), 60,
                reason, null, reason, reason.copy(text = "Бумага может вырасти"), reason.copy(text = "Есть риск"))
        }
        val first = idea(share)
        val second = idea(otherShare)
        request.instrumentTypes[first.instrumentRef] shouldBe InstrumentType.SHARE
        input.hasSellEvidence(request, "A1", first.instrumentRef) shouldBe true
        input.hasSellEvidence(request, "A2", first.instrumentRef) shouldBe false
        input.hasSellEvidence(request, "A1", first.instrumentRef, emptyList()) shouldBe false
        fun check(vararg ideas: TradeIdea, source: DigestInput = input): DigestInput {
            val decisions = DecisionSet(false, listOf(first.reason), emptyList(), emptyList(), ideas.toList())
            return source.assessTrades(source.modelRequest(), Commentary.Valid(decisions))
        }
        val rows = check(first, second.copy(reason = first.reason)).recommendations
        rows.single { it.uid == otherShare }.blocks shouldBe setOf("EVIDENCE")
        val accepted = requireNotNull(rows.single { it.uid == share }.trade)
        accepted.lots shouldBe 2
        accepted.lotSize shouldBe 2
        accepted.cashAfterRub.compareTo(BigDecimal("849.68")) shouldBe 0
        val excess = request.facts.single { it.id == first.reason.evidence.single() }
        fun sellWith(fact: ru.enzolu.invest.domain.digest.Fact) = input.assessTrades(
            request.copy(facts = request.facts - excess + fact),
            Commentary.Valid(DecisionSet(false, listOf(first.reason), emptyList(), emptyList(), listOf(first))),
        ).recommendations.single()
        listOf(excess.copy(accountRef = null), excess.copy(instrumentRef = null),
            excess.copy(date = today.minusDays(1)), excess.copy(value = FactValue.Decimal(BigDecimal.ZERO, FactUnit.PERCENT_POINTS)),
            excess.copy(value = FactValue.Decimal(BigDecimal.ONE, FactUnit.PERCENT)),
            excess.copy(source = FactSource.TINVEST)).forEach { invalid ->
            sellWith(invalid).blocks shouldBe setOf("EVIDENCE")
        }
        val sell = ReviewDecision(ReviewAction.SELL, first.accountRef, first.instrumentRef,
            reason = first.reason, counterArgument = first.counterArgument, uncertainty = first.uncertainty)
        fun review(decision: ReviewDecision): DigestInput {
            val model = DecisionSet(false, listOf(first.reason), emptyList(), emptyList(), listOf(first), listOf(decision))
            return input.assessTrades(request.copy(portfolioReview = true), Commentary.Valid(model))
        }
        review(sell).recommendations.single().trade shouldBe accepted
        val hold = sell.copy(action = ReviewAction.HOLD)
        val contrary = DecisionSet(false, listOf(first.reason), emptyList(), emptyList(), listOf(first), listOf(hold))
        val evening = input.assessTrades(request, Commentary.Valid(contrary))
        evening.recommendations shouldBe emptyList()
        evening.tradeNotices.single() shouldContain "противоречат"
        val linked = sell.copy(action = ReviewAction.REPLACE, replacementInstrumentRef = second.instrumentRef)
        input.assessTrades(request, Commentary.Valid(contrary.copy(review = listOf(linked))))
            .recommendations.none { it.trade != null } shouldBe true
        val opinionOnly = input.assessTrades(request, Commentary.Valid(contrary.copy(trades = emptyList())))
        opinionOnly.recommendations shouldBe emptyList()
        for (conflicting in listOf(sell.copy(action = ReviewAction.BUY), sell.copy(accountRef = "A2"))) {
            val skipped = review(conflicting)
            skipped.recommendations shouldBe emptyList()
            skipped.recommendationConflicts.single() shouldContain "SAME"
            skipped.tradeReviews shouldBe emptyList()
        }
        val replacement = review(sell.copy(action = ReviewAction.REPLACE, replacementInstrumentRef = second.instrumentRef))
        replacement.recommendations.none { it.trade != null } shouldBe true
        replacement.recommendationConflicts.single() shouldContain "SAME"
        check(first, source = input.copy(accountRefsById = mapOf(1L to "A1", 2L to "A1")))
            .recommendations.single().blocks shouldBe setOf("ACCOUNT")
        check(first, source = input.copy(accountRefsById = mapOf(2L to "A1")))
            .recommendations.single().blocks shouldBe setOf("ACCOUNT")
        val levels = ru.enzolu.invest.domain.digest.PriceLevels(BigDecimal("190"), BigDecimal("210"), BigDecimal("180"))
        val ranged = check(first.copy(levels = levels)).recommendations.single()
        val trade = requireNotNull(ranged.trade)
        trade.referenceRub.compareTo(BigDecimal("200")) shouldBe 0
        trade.amountRub.compareTo(BigDecimal("759.696")) shouldBe 0
        trade.levels shouldBe levels
        val pending = ru.enzolu.invest.domain.digest.Recommendation(ranged, 7, 7, null, 1, today.plusDays(1), now.minusSeconds(86400))
        val priorRange = input.copy(previousRecommendations = listOf(pending))
        check(source = priorRange).tradeNotices.single() shouldContain "нет данных"
        val hit = ru.enzolu.invest.analytics.policy.MainSessionRange(share, now.minusSeconds(900),
            CurrencyCode.RUB, BigDecimal("187"), BigDecimal("195"))
        marketStore.bars.saveAll(listOf(DailyBar("SAME", "TQBR", today, BigDecimal("190"), QuoteUnit.CURRENCY, null,
            main = ru.enzolu.invest.domain.market.SessionPrices(hit.low, hit.high, BigDecimal("190")))))
        val tracked = priorRange.loadSessions(marketStore.bars)
        tracked.tradeSessions[share] shouldBe listOf(hit)
        val triggered = check(source = tracked)
        triggered.tradeNotices.single() shouldContain "диапазон"
        triggered.tradeTriggers.single().at shouldBe hit.endedAt
        triggered.tradeCloses shouldBe emptyList()
        val repeated = check(source = tracked.copy(previousRecommendations = listOf(pending.copy(triggeredAt = hit.endedAt))))
        repeated.tradeTriggers shouldBe emptyList()
        repeated.tradeNotices.none { "диапазон" in it } shouldBe true
        val cancelled = check(source = tracked.copy(tradeSessions = mapOf(share to listOf(hit.copy(low = BigDecimal("180"))))))
        cancelled.tradeTriggers shouldBe emptyList()
        cancelled.tradeCloses.single().reason.name shouldBe "INVALIDATED"
        cancelled.tradeNotices.single() shouldContain "отменена"
        check(first, first).recommendations.single().blocks shouldBe setOf("DUPLICATE")
        check(first.copy(accountRef = "A2")).recommendations.single().blocks shouldBe setOf("EVIDENCE")
        check(first.copy(side = ru.enzolu.invest.domain.policy.TradeSide.BUY, valuation = first.reason))
            .recommendations.single().blocks.contains("VALUATION") shouldBe true
        val peFact = ru.enzolu.invest.domain.digest.Fact(
            "F901", FactMetric.PE_RATIO, FactValue.Decimal(BigDecimal("8.5"), FactUnit.RATIO),
            FactSource.TINVEST, today.minusDays(3), accountRef = "A1", instrumentRef = input.instrumentUids.entries.single { it.value == share }.key,
        )
        val shareRef = requireNotNull(peFact.instrumentRef)
        val withPe = input.copy(sheet = input.sheet.copy(
            facts = input.sheet.facts + peFact,
            accounts = input.sheet.accounts.map { account ->
                account.copy(holdings = account.holdings.map { holding ->
                    if (holding.instrumentRef == shareRef) holding.copy(factIds = holding.factIds + peFact.id) else holding
                })
            },
        ))
        val peRequest = requireNotNull(withPe.modelRequest())
        withPe.heldValuation(peRequest, "A1", shareRef, InstrumentType.SHARE) shouldBe setOf(peFact.id)
        withPe.heldValuation(peRequest, "A1", shareRef, InstrumentType.SHARE, emptySet()) shouldBe emptySet()
        withPe.heldValuation(peRequest, "A1", shareRef, InstrumentType.ETF) shouldBe emptySet()
        peRequest.facts.any { it.id == peFact.id } shouldBe true
        peRequest.facts.single { it.id == peFact.id }.accountRef shouldBe "A1"
        peRequest.facts.single { it.id == peFact.id }.instrumentRef shouldBe shareRef
        val buyWithPe = first.copy(
            side = ru.enzolu.invest.domain.policy.TradeSide.BUY,
            valuation = EvidenceStatement("Мультипликатор компании [${peFact.id}]", listOf(peFact.id)),
        )
        buyWithPe.instrumentRef shouldBe shareRef
        ru.enzolu.invest.digest.decision.DecisionValidator.validTradeText(peRequest, buyWithPe) shouldBe true
        val peRecommendation = withPe.assessTrades(peRequest, Commentary.Valid(DecisionSet(
            false, listOf(first.reason), emptyList(), emptyList(), listOf(buyWithPe),
        ))).recommendations.single()
        peRecommendation.blocks.contains("VALUATION") shouldBe false
        val heldFund = withPe.copy(analyses = withPe.analyses.mapValues { (_, account) ->
            account.copy(positions = account.positions.map { view ->
                if (view.position.instrumentUid == share) view.copy(instrument = stock.copy(type = InstrumentType.ETF))
                else view
            })
        })
        heldFund.assessTrades(peRequest, Commentary.Valid(DecisionSet(
            false, listOf(first.reason), emptyList(), emptyList(), listOf(buyWithPe),
        ))).recommendations.single().blocks.contains("VALUATION") shouldBe true

        val yieldFact = peFact.copy(
            id = "F902", metric = FactMetric.DIVIDEND_YIELD,
            value = FactValue.Decimal(BigDecimal("6.25"), FactUnit.PERCENT),
        )
        val withYield = input.copy(sheet = input.sheet.copy(
            facts = input.sheet.facts + yieldFact,
            accounts = input.sheet.accounts.map { account ->
                account.copy(holdings = account.holdings.map { holding ->
                    if (holding.instrumentRef == shareRef) holding.copy(factIds = holding.factIds + yieldFact.id) else holding
                })
            },
        ))
        val yieldRequest = requireNotNull(withYield.modelRequest())
        val buyWithYield = first.copy(
            side = ru.enzolu.invest.domain.policy.TradeSide.BUY,
            valuation = EvidenceStatement("Дивидендная доходность [${yieldFact.id}]", listOf(yieldFact.id)),
        )
        withYield.assessTrades(yieldRequest, Commentary.Valid(DecisionSet(
            false, listOf(first.reason), emptyList(), emptyList(), listOf(buyWithYield),
        ))).recommendations.single().blocks.contains("VALUATION") shouldBe false
        check(first.copy(maxBudgetRub = BigDecimal("1200"))).recommendations.single().blocks shouldBe setOf("BUDGET")
        check(first, source = base).recommendations.single().blocks shouldBe setOf("PRICE")
        check(first.copy(reason = first.reason.copy(text = "<b>Срочно</b>"))).recommendations.single().blocks shouldBe setOf("EVIDENCE")
        val event = ru.enzolu.invest.domain.digest.DividendSignal.CANCELLED
        val onEvent = first.copy(onEvent = event)
        check(onEvent).recommendations.single().blocks shouldBe setOf("EVENT")
        val declaration = dividend(today.plusDays(5))
        this.check(share, CorporateKind.DIVIDEND, 1, declaration, at = now.minusSeconds(86400))
        val eventProposal = Commentary.Valid(DecisionSet(false, listOf(first.reason), emptyList(), emptyList(), listOf(onEvent)))
        val enabled = input.loadDividendSignals(checks, eventProposal)
        enabled.dividendCoverage shouldBe setOf(share)
        val conditional = check(onEvent, source = enabled).recommendations.single()
        conditional.trade?.onEvent shouldBe event
        val issuedEvent = pending.copy(draft = conditional)
        val withoutEvent = enabled.copy(previousRecommendations = listOf(issuedEvent))
        check(source = withoutEvent).tradeTriggers shouldBe emptyList()
        val known = ru.enzolu.invest.analytics.policy.ConfirmedEvent(share, event.name, now.minusSeconds(15))
        this.check(share, CorporateKind.DIVIDEND, 2, declaration.copy(type = "Cancelled"), at = known.at)
        val withEvent = withoutEvent.loadDividendSignals(checks, Commentary.Absent(NoCommentary.DISABLED))
        withEvent.tradeEvents[share] shouldBe listOf(known)
        this.check(share, CorporateKind.DIVIDEND, 3, at = now, failure = CorporateFailure.UNAVAILABLE)
        check(source = withoutEvent.loadDividendSignals(checks, eventProposal)).tradeTriggers shouldBe emptyList()
        check(source = withEvent).tradeTriggers.single().at shouldBe known.at
        check(source = withEvent).tradeNotices.single() shouldContain "отмену дивиденда"
        check(first.copy(invalidateOn = event), source = enabled).recommendations.single().trade?.invalidateOn shouldBe event
        val previousTrade = ru.enzolu.invest.domain.digest.Recommendation(rows.single { it.uid == share },
            2, 2, null, 1, today.plusDays(1), now.minusSeconds(30))
        val prior = input.copy(previousRecommendations = listOf(previousTrade))
        check(first, source = prior).recommendations.single().blocks shouldBe setOf("ACTIVE")
        val earlier = prior.copy(previousRecommendations = listOf(previousTrade.copy(deliveredAt = now.minusSeconds(86400))))
        val change = first.copy(review = ru.enzolu.invest.domain.digest.ReviewKind.MODIFIED, lots = 1)
        check(change, source = prior).recommendations.single().blocks shouldBe setOf("REVIEW")
        val revised = check(change, source = earlier)
        revised.recommendations.single().trade?.lots shouldBe 1
        revised.tradeReviews.single().issuedRunId shouldBe previousTrade.createdRunId
        val cancel = first.copy(review = ru.enzolu.invest.domain.digest.ReviewKind.CANCELLED)
        check(cancel, source = earlier).tradeReviews.single().kind.name shouldBe "CANCELLED"
        check(cancel, source = earlier).recommendations shouldBe emptyList()
        check(change.copy(maxBudgetRub = BigDecimal.ONE), source = earlier).tradeReviews shouldBe emptyList()
        val confirm = first.copy(review = ru.enzolu.invest.domain.digest.ReviewKind.UNCHANGED)
        check(confirm, source = earlier).tradeReviews.single().kind.name shouldBe "UNCHANGED"
        check(confirm, source = earlier).recommendations shouldBe emptyList()
        check(confirm.copy(lots = 1), source = earlier).tradeReviews shouldBe emptyList()
        val mixed = check(confirm.copy(lots = 1), second, source = earlier)
        val isolated = check(second).recommendations.single().trade
        mixed.recommendations.single { it.uid == otherShare }.trade?.cashAfterRub shouldBe isolated?.cashAfterRub
        val fill = Operation("synthetic", 1, null, now.minusSeconds(10), OperationType.SELL, "SELL",
            OperationState.EXECUTED, share, BigDecimal.ONE, money("200"), money("200"))
        val afterEvent = withEvent.copy(analyses = withEvent.analyses.mapValues { it.value.copy(tradeOperations = listOf(fill)) })
        check(source = afterEvent).tradeCloses.single().reason.name shouldBe "EXECUTED"
        val invalid = check(first.copy(invalidateOn = event), source = enabled).recommendations.single()
        check(source = afterEvent.copy(previousRecommendations = listOf(pending.copy(draft = invalid))))
            .tradeCloses.single().reason.name shouldBe "INVALIDATED"
        val matched = prior.copy(analyses = prior.analyses.mapValues { it.value.copy(tradeOperations = listOf(fill)) })
        check(change, source = matched).tradeReviews shouldBe emptyList()
        check(source = matched).tradeNotices.single() shouldContain "найдена операция"
        check(source = matched).tradeCloses.single().quantity shouldBe BigDecimal.ONE
        check(source = matched).tradeCloses.single().averageRub?.compareTo(BigDecimal("200")) shouldBe 0
        check(source = prior).tradeCloses shouldBe emptyList()
    }

    @Test
    fun `a wrong unit cannot be promoted to an index close by the market snapshot`() {
        val index = DailyBar("RGBITR", "SNDX", today, BigDecimal("600"), QuoteUnit.POINTS, null)
        val overview = ru.enzolu.invest.digest.analysis.MarketOverview(marketStore, Clock.fixed(now, ZoneOffset.UTC))
        fun hasIndex(market: MarketSnapshot) = source(listOf(stored(account(1), snapshot(1))), market).build(now)
            .sheet.facts.any { it.metric == FactMetric.INDEX_CLOSE && it.dimension == "RGBITR" }
        marketStore.bars.saveAll(listOf(index.copy(unit = QuoteUnit.CURRENCY)))
        hasIndex(overview.snapshot()) shouldBe false
        marketStore.bars.saveAll(listOf(index))
        val correct = overview.snapshot()
        hasIndex(correct) shouldBe true
        hasIndex(correct.copy(indices = correct.indices.map {
            if (it.series.secid == "RGBITR") it.copy(series = it.series.copy(board = "RTSI")) else it
        })) shouldBe false
    }

    @Test
    fun `fixed OFZ uses fresh issue yield, a curve and accrued interest per bond`() {
        val bond = instrument(share, "BOND").copy(type = InstrumentType.BOND, classCode = "TQOB",
            nominal = money("200"), sector = "government")
        val schedule = BondSchedule("BOND", rub, listOf(Coupon(today.plusYears(1), null, null, BigDecimal("30"), null)),
            listOf(Amortization(today.plusYears(1), BigDecimal("200"), true)), emptyList(), now)
        marketStore.bondSchedules.upsert(schedule)
        val current = snapshot(1, total = money("21010"), cash = money("20000"),
            positions = listOf(position(accrued = money("10")).copy(averagePrice = money("190"))))
        fun digest() = analytical(current, mapOf(share to bond))
        val metrics = requireNotNull(digest().analyses.getValue("A1").positions.single().bond?.metrics)
            as ru.enzolu.invest.analytics.bond.FixedBondMetrics
        fun bars(yieldPercent: BigDecimal) = (0L..25L).map { offset ->
            DailyBar("BOND", "TQOB", today.minusDays(offset), BigDecimal("100"), QuoteUnit.PERCENT_OF_NOMINAL,
                BigDecimal("10000000"), BigDecimal("2"), yieldPercent)
        }
        marketStore.bars.saveAll(bars(metrics.ytm.toPercent().setScale(4, java.math.RoundingMode.HALF_UP).stripTrailingZeros()))
        val base = digest()
        fun fact(id: String, metric: FactMetric, amount: String, unit: ru.enzolu.invest.domain.digest.FactUnit, dim: String) =
            ru.enzolu.invest.domain.digest.Fact(id, metric, FactValue.Decimal(BigDecimal(amount), unit),
                ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS, today, dimension = dim)
        val extra = listOf(
            fact("F900", FactMetric.INDEX_CLOSE, "600", ru.enzolu.invest.domain.digest.FactUnit.POINTS, "RGBITR"),
            fact("F901", FactMetric.CURVE_YIELD, "10", ru.enzolu.invest.domain.digest.FactUnit.PERCENT, "1"))
        val source = base.copy(sheet = base.sheet.copy(facts = base.sheet.facts + extra))
        val request = requireNotNull(source.modelRequest())
        val yield = request.facts.single { it.metric == FactMetric.BOND_YIELD }
        request.instrumentTypes["I1"] shouldBe InstrumentType.BOND
        request.bondCurveRefs shouldBe mapOf(yield.id to "F901")
        source.heldValuation(request, "A1", "I1", InstrumentType.BOND) shouldBe setOf(yield.id, "F901")
        source.heldValuation(request, "A1", "I1", InstrumentType.BOND, listOf(yield.id)) shouldBe emptySet()
        source.heldValuation(request, "A2", "I1", InstrumentType.BOND) shouldBe emptySet()
        val reason = EvidenceStatement("Доходность выпуска [${yield.id}] выше кривой [F901]", listOf(yield.id, "F901"))
        val idea = TradeIdea("A1", "I1", ru.enzolu.invest.domain.policy.TradeSide.BUY, 2, BigDecimal("405"),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, today.plusDays(2), 90, reason, reason, reason,
            reason.copy(text = "Цена может снизиться"), reason.copy(text = "Есть риск"))
        fun result(trade: TradeIdea) = source.assessTrades(request, Commentary.Valid(DecisionSet(false, listOf(reason),
            emptyList(), emptyList(), listOf(trade)))).recommendations.single()
        result(idea).blocks shouldBe emptySet()
        val priorBuy = ru.enzolu.invest.domain.digest.ExecutedBuy(1L, share, now.minusSeconds(86400), reason.text)
        fun repeat(proposed: TradeIdea, prior: ru.enzolu.invest.domain.digest.ExecutedBuy) =
            source.copy(executedBuys = listOf(prior)).assessTrades(request, Commentary.Valid(
                DecisionSet(false, listOf(reason), emptyList(), emptyList(), listOf(proposed)))).recommendations.single()
        repeat(idea, priorBuy).blocks shouldBe setOf("REPEAT")
        val changed = idea.copy(reason = reason.copy(text = "Новая оценка доходности выпуска"))
        repeat(changed, priorBuy.copy(at = now.minusSeconds(10))).blocks shouldBe setOf("REPEAT")
        repeat(changed, priorBuy).blocks shouldBe emptySet()
        val terms = requireNotNull(result(idea).trade)
        terms.amountRub.compareTo(BigDecimal("404.1616")) shouldBe 0
        terms.referenceRub.compareTo(BigDecimal("202")) shouldBe 0
        val proof = requireNotNull(terms.bondQuote)
        proof.nominalRub.compareTo(BigDecimal("200")) shouldBe 0
        proof.accruedRub.compareTo(BigDecimal("2")) shouldBe 0
        proof.cleanPoints.compareTo(BigDecimal("100")) shouldBe 0
        proof.nominalValidThrough shouldBe today.plusYears(1).minusDays(1)
        proof.matches(share, "BOND", today, terms.referenceRub) shouldBe true
        fun mismatched(bar: DailyBar) = source.copy(analyses = source.analyses.mapValues { (_, account) ->
            account.copy(positions = account.positions.map { it.copy(recentBars = listOf(bar)) })
        }).assessTrades(request, Commentary.Valid(DecisionSet(false, listOf(reason), emptyList(), emptyList(),
            listOf(idea)))).recommendations.single().trade?.bondQuote
        val bar = bars(BigDecimal.TEN).first()
        fun evidence(terms: BondSchedule?) = bond.bondQuote(bar, terms, now, BigDecimal("202"))
        evidence(null)?.nominalValidThrough shouldBe null
        evidence(schedule.copy(amortizations = listOf(Amortization(today.plusDays(2), BigDecimal.ZERO, false))))
            ?.nominalValidThrough shouldBe null
        evidence(schedule.copy(amortizations = listOf(Amortization(today.plusDays(2), BigDecimal("50"), false),
            Amortization(today.plusYears(1), BigDecimal("150"), true))))?.nominalValidThrough shouldBe today.plusDays(1)
        evidence(schedule.copy(amortizations = listOf(Amortization(today.plusDays(2), BigDecimal("150"), true))))
            ?.nominalValidThrough shouldBe null
        mismatched(bar.copy(board = "TQCB")) shouldBe null
        mismatched(bar.copy(accruedInterest = null)) shouldBe null
        mismatched(bar.copy(close = BigDecimal("101"))) shouldBe null
        mismatched(bar.copy(date = today.minusDays(1))) shouldBe null
        result(idea.copy(maxBudgetRub = BigDecimal("404"))).blocks shouldBe setOf("BUDGET")
        result(idea.copy(valuation = reason.copy(text = "Доходность", evidence = listOf(yield.id)))).blocks shouldBe setOf("VALUATION")
        val curve = request.facts.single { it.id == "F901" }
        fun withCurve(vararg points: ru.enzolu.invest.domain.digest.Fact): Set<String> {
            val changed = source.copy(sheet = source.sheet.copy(facts = source.sheet.facts - curve + points))
            return changed.assessTrades(changed.modelRequest(), Commentary.Valid(DecisionSet(
                false, listOf(reason), emptyList(), emptyList(), listOf(idea),
            ))).recommendations.single().blocks
        }
        withCurve(curve.copy(dimension = "10")) shouldBe setOf("VALUATION")
        withCurve(curve.copy(dimension = "10"), curve.copy(id = "F903")) shouldBe setOf("VALUATION")
        withCurve(curve, curve.copy(id = "F903")) shouldBe setOf("VALUATION")
        withCurve(curve.copy(value = FactValue.Decimal(BigDecimal.ONE, FactUnit.POINTS))) shouldBe setOf("VALUATION")
        withCurve(curve.copy(accountRef = "A1", instrumentRef = "I1")) shouldBe setOf("VALUATION")
        val threeYears = curve.copy(id = "F903", dimension = "3")
        val twoTenors = source.copy(sheet = source.sheet.copy(facts = source.sheet.facts + threeYears))
        fun linkedCurve(duration: String?) = twoTenors.copy(analyses = twoTenors.analyses.mapValues { (_, account) ->
            account.copy(positions = account.positions.map { view ->
                view.copy(bond = view.bond?.copy(metrics = duration?.let { metrics.copy(macaulayYears = BigDecimal(it)) }))
            })
        }).modelRequest()!!.bondCurveRefs[yield.id]
        linkedCurve("2.8") shouldBe threeYears.id
        linkedCurve("2.0") shouldBe null
        linkedCurve(null) shouldBe null
        val pe = ru.enzolu.invest.domain.digest.Fact(
            "F902", FactMetric.PE_RATIO, FactValue.Decimal(BigDecimal("8.5"), FactUnit.RATIO),
            FactSource.TINVEST, today, accountRef = "A1", instrumentRef = "I1",
        )
        val bondWithPe = source.copy(sheet = source.sheet.copy(
            facts = source.sheet.facts + pe,
            accounts = source.sheet.accounts.map { account ->
                account.copy(holdings = account.holdings.map { holding ->
                    if (holding.instrumentRef == "I1") holding.copy(factIds = holding.factIds + pe.id) else holding
                })
            },
        ))
        val bondPeRequest = requireNotNull(bondWithPe.modelRequest())
        bondWithPe.assessTrades(bondPeRequest, Commentary.Valid(DecisionSet(
            false, listOf(reason), emptyList(), emptyList(), listOf(idea.copy(
                valuation = EvidenceStatement("Доходность и мультипликатор [${yield.id}] [${pe.id}]", listOf(yield.id, pe.id)),
            )),
        ))).recommendations.single().blocks shouldBe setOf("VALUATION")
        bondWithPe.assessTrades(bondPeRequest, Commentary.Valid(DecisionSet(
            false, listOf(reason), emptyList(), emptyList(), listOf(idea.copy(
                valuation = EvidenceStatement("Мультипликатор компании [${pe.id}]", listOf(pe.id)),
            )),
        ))).recommendations.single().blocks shouldBe setOf("VALUATION")
        bondPeRequest.facts.none { it.metric == FactMetric.PE_RATIO } shouldBe false
        marketStore.bars.saveAll(bars(BigDecimal("99")))
        digest().modelRequest()!!.facts.none { it.metric == FactMetric.BOND_YIELD } shouldBe true
        digest().modelRequest()!!.facts.none { it.metric == FactMetric.PE_RATIO } shouldBe true
    }

    private val checks = CorporateChecks()

    private fun corporateCalendar(instruments: Collection<Instrument>): CorporateCalendar {
        val catalogue = InMemoryInstruments().apply { instruments.forEach(::upsert) }
        return CorporateCalendar(CorporateUniverse(history, ledger, catalogue), checks, marketStore.bondSchedules)
    }

    private fun check(
        uid: InstrumentUid,
        kind: CorporateKind,
        id: Long,
        vararg rows: CorporateRow,
        at: Instant = now.minusSeconds(60),
        failure: CorporateFailure? = null,
    ) = checks.append(CorporateCheck(CorporateKey(uid, kind), EventWindow.of(today, kind), at, at,
        rows.toList().takeIf { failure == null }, failure, id))

    private fun LocalDate.utc() = atStartOfDay(ZoneOffset.UTC).toInstant()

    private fun dividend(record: LocalDate = today, lastBuy: LocalDate = yesterday, payment: LocalDate? = null) =
        DividendRow(record.utc(), money("10"), lastBuy.utc(), payment?.utc(), type = "Regular Cash")

    private fun report(day: LocalDate, number: Int = 4) = ReportRow(day.utc(), 2026, number, "PERIOD_TYPE_QUARTER")

    private fun render(input: DigestInput) = DailyDigestRenderer().render(input, DigestRole.PREVIEW,
        Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")

    private class CorporateChecks : CorporateEventsRepository {
        private val checks = mutableListOf<CorporateCheck>()
        val readAt = mutableListOf<Instant>()
        var fail = false

        override fun append(check: CorporateCheck) { checks += check }
        override fun pending(asOf: Instant): Map<InstrumentUid, LocalDate> {
            readAt += asOf
            check(!fail) { "internal repository detail" }
            return emptyMap()
        }
        override fun history(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>> {
            readAt += asOf
            check(!fail) { "internal repository detail" }
            return checks.filter { it.key in keys && it.completedAt <= asOf }.groupBy { it.key }
        }
    }

    private fun flow(id: String, at: Instant, value: String) = Operation(
        id, 1, null, at, OperationType.INPUT, "INPUT",
        OperationState.EXECUTED, null, null, null, money(value))

    @Test
    fun `concentration evidence reports excess over hard thresholds without issuer identities`() {
        val input = analytical()
        val request = input.modelRequest()!!
        val limits = request.facts.filter { it.metric == FactMetric.LIMIT_EXCESS }
        val position = limits.single { it.dimension == "POSITION_SHARE_HARD" }
        position.instrumentRef shouldBe "I1"
        (position.value as FactValue.Decimal).amount.setScale(2, java.math.RoundingMode.HALF_EVEN) shouldBe BigDecimal("83.24")
        val issuer = limits.single { it.dimension == "ISSUER_SHARE_HARD" }
        (issuer.value as FactValue.Decimal).amount.setScale(2, java.math.RoundingMode.HALF_EVEN) shouldBe BigDecimal("77.24")
        request.facts.any { it.dimension?.contains(share.value) == true } shouldBe false
    }

    @Test
    fun `stale or absent closes are reported rather than silently suggesting a flat market`() {
        val html = DailyDigestRenderer().render(analytical(), DigestRole.PREVIEW,
            Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")
        html shouldContain "Нет пары закрытий MOEX: SAME"
        html.lines().count { it.startsWith("Нет рыночных данных:") } shouldBe 0
        html shouldContain "Рыночные данные недоступны."
    }

    @Test
    fun `only three largest moves are projected and their dates can be cited`() {
        val holdings = (1..5).map { position(uid = InstrumentUid("share-$it"), quantity = "1", value = "200") }
        val instruments = holdings.mapIndexed { index, position ->
            position.instrumentUid to instrument(position.instrumentUid, "TEST${index + 1}")
        }.toMap()
        marketStore.bars.saveAll((1..5).flatMap { n -> listOf(
            DailyBar("TEST$n", "TQBR", yesterday, BigDecimal("100"), QuoteUnit.CURRENCY, null),
            DailyBar("TEST$n", "TQBR", today, BigDecimal(100 - n), QuoteUnit.CURRENCY, null),
        ) })
        val input = analytical(snapshot(1, positions = holdings), instruments)
        input.sheet.facts.count { it.metric == FactMetric.CLOSE_CHANGE } shouldBe 5
        val request = input.modelRequest()!!
        val moves = request.facts.filter { it.metric == FactMetric.CLOSE_CHANGE }
        moves.map { request.instrumentCodes[it.instrumentRef] }.toSet() shouldBe setOf("TEST3", "TEST4", "TEST5")
        request.facts.single { it.metric == FactMetric.CLOSE_FROM }.value shouldBe FactValue.Day(yesterday)
        request.facts.single { it.metric == FactMetric.CLOSE_TO }.value shouldBe FactValue.Day(today)
    }

    @Test
    fun `evening closes include a split after the intraday portfolio snapshot but not tomorrow's split`() {
        val accounts = listOf(stored(account(1), snapshot(1, takenAt = today.utc().plusSeconds(7 * 3600)),
            mapOf(share to corporateShare(share, "TEST"))))
        closes("TEST", "50")
        val split = ru.enzolu.invest.analytics.portfolio.InstrumentAction(share, share, today.utc().plusSeconds(9 * 3600), 2, 1, "issuer")
        val input = analyticalSource(accounts, actions = listOf(split, split.copy(effectiveAt = today.plusDays(1).utc()))).build(now)
        val move = input.sheet.facts.single { it.metric == FactMetric.CLOSE_CHANGE }
        (move.value as FactValue.Decimal).amount.signum() shouldBe 0
        move.formula shouldBe "end / (start * 1 / 2) - 1"
    }

    @Test
    fun `snapshot attribution excludes splits after the opening observation even on the same Moscow date`() {
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to corporateShare(share, "TEST"))))
        val start = yesterday.utc().plusSeconds(7 * 3600)
        history.save(previous.copy(takenAt = start))
        val split = ru.enzolu.invest.analytics.portfolio.InstrumentAction(share, share, start, 2, 1, "issuer")
        fun contributions(at: Instant) = analyticalSource(accounts, actions = listOf(split.copy(effectiveAt = at)))
            .build(now).sheet.facts.count { it.metric == FactMetric.PRICE_CONTRIBUTION }
        contributions(start) shouldBe 1
        contributions(start.plusSeconds(3600)) shouldBe 0
        contributions(now) shouldBe 0
        contributions(now.plusSeconds(1)) shouldBe 1
    }

    @Test
    fun `split keeps original close inputs and excludes ambiguous dividend and price contributions`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        history.save(previous)
        closes("TEST", "51")
        check(share, CorporateKind.DIVIDEND, 17, dividend())
        val split = ru.enzolu.invest.analytics.portfolio.InstrumentAction(share, share, today.utc().minusSeconds(10800), 2, 1, "private")
        val input = analyticalSource(accounts, corporateCalendar(listOf(equity)), listOf(split)).build(now)
        val move = input.sheet.facts.single { it.metric == FactMetric.CLOSE_CHANGE }
        (move.value as FactValue.Decimal).amount.compareTo(BigDecimal("0.02")) shouldBe 0
        move.formula shouldBe "end / (start * 1 / 2) - 1"
        input.sheet.facts.filter { it.id in move.inputs }.map {
            (it.value as FactValue.Decimal).amount.intValueExact()
        } shouldBe listOf(100, 51)
        input.sheet.corporate.orEmpty().none { it.role == "ADJUSTED_CLOSE" } shouldBe true
        input.sheet.facts.none { it.metric == FactMetric.PRICE_CONTRIBUTION } shouldBe true
        input.sheet.facts.any { it.metric == FactMetric.TWR } shouldBe true
        input.modelRequest()!!.toString() shouldNotContain "private"
    }

    @Test
    fun `dividend scenario links raw close observations without changing model facts or TWR`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        history.save(previous)
        closes("TEST", "89")
        // The payment label crosses midnight in Moscow. It must not reappear from reference terms.
        check(share, CorporateKind.DIVIDEND, 17, dividend().copy(payment = today.plusDays(10).utc().plusSeconds(23 * 3600)))
        check(share, CorporateKind.REPORT, 18)

        val disabled = analyticalSource(accounts).build(now)
        checks.readAt shouldBe emptyList()
        disabled.sheet.corporate shouldBe null
        render(disabled) shouldNotContain "После последнего дня покупки:"
        val input = analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now)
        val without = input.copy(sheet = input.sheet.copy(corporate = null))

        input.modelRequest()!!.withoutCorporateContext() shouldBe without.modelRequest()!!.withoutCorporateContext()
        input.modelRequest()!!.withoutCorporateContext() shouldBe disabled.modelRequest()!!.withoutCorporateContext()
        input.sheet.facts shouldBe without.sheet.facts
        input.sheet.facts shouldBe disabled.sheet.facts
        input.sheet.instruments shouldBe without.sheet.instruments
        input.sheet.instruments shouldBe disabled.sheet.instruments
        input.sheet.facts.any { it.metric == FactMetric.TWR } shouldBe true
        checks.readAt.toSet() shouldBe setOf(now)

        val move = input.sheet.facts.single { it.metric == FactMetric.CLOSE_CHANGE }
        (move.value as FactValue.Decimal).amount.compareTo(BigDecimal("-0.11")) shouldBe 0
        val local = requireNotNull(input.sheet.corporate)
        val evidence = local.single { it.role == "ADJUSTED_CLOSE" }
        evidence.accountRef shouldBe "A1"
        evidence.subject shouldBe "I1"
        evidence.date shouldBe today
        evidence.checkId shouldBe 17L
        evidence.checkedAt shouldBe now.minusSeconds(60)
        evidence.formula shouldBe "(P1 + D - P0) / P0"
        evidence.inputs shouldBe listOf(move.id) + move.inputs
        evidence.values["lastBuy"] shouldBe yesterday.toString()
        evidence.values["record"] shouldBe today.toString()
        evidence.values["payment"] shouldBe null
        local.none { it.role == "PAYMENT" } shouldBe true
        evidence.values["perShare"] shouldBe "10.000000000"
        evidence.values["currency"] shouldBe "RUB"
        evidence.values["p0"] shouldBe "100"
        evidence.values["p1"] shouldBe "89"
        evidence.values["adjustedRatio"] shouldBe "-0.010000000000"
        shouldThrow<UnsupportedOperationException> {
            (evidence.values as MutableMap)["perShare"] = "900"
        }
        shouldThrow<UnsupportedOperationException> {
            (input.sheet.corporate as MutableList).clear()
        }
    }

    @Test
    fun `share comparisons follow each account rank and a shared report renders once`() {
        val equities = (1..4).map { corporateShare(InstrumentUid("share-$it"), "TEST$it") }
        equities.forEachIndexed { index, equity ->
            closes(equity.ticker, (99 - index).toString())
            check(equity.uid, CorporateKind.DIVIDEND, index + 1L, dividend())
            val reports = if (index == 0) arrayOf(report(today.plusDays(1))) else emptyArray()
            check(equity.uid, CorporateKind.REPORT, index + 5L, *reports)
        }
        val positions = equities.map { position(it.uid, "1", "200") }
        val accounts = listOf(
            stored(account(3), snapshot(3, total = money("250"), positions = positions.take(1)), equities.associateBy { it.uid }),
            stored(account(2, BrokerAccountType.DFA), null),
            stored(account(1), snapshot(1, total = money("850"), positions = positions), equities.associateBy { it.uid }),
        )

        val input = analyticalSource(accounts, corporateCalendar(equities)).build(now)
        val evidence = input.sheet.corporate!!.filter { it.role == "ADJUSTED_CLOSE" }
        evidence.groupBy { it.accountRef }.mapValues { (_, rows) -> rows.map { it.subject }.toSet() } shouldBe
            mapOf("A1" to setOf("I2", "I3", "I4"), "A3" to setOf("I1"))
        render(input).lineSequence().count { "публикация отчёта" in it } shouldBe 1
    }

    @Test
    fun `digest keeps coupon rows and shows only the five nearest share rows through day fourteen`() {
        val equity = corporateShare(share, "TEST")
        val bond = instrument(otherShare, "BOND").copy(type = InstrumentType.BOND, classCode = "TQCB", nominal = money("200"))
        val catalogue = listOf(equity, bond).associateBy { it.uid }
        val accounts = listOf(stored(account(1), snapshot(1, total = money("1250"), positions = listOf(
            position(), position(otherShare, "1", "200", accrued = money("0")),
        )), catalogue))
        marketStore.bondSchedules.upsert(BondSchedule("BOND", rub,
            listOf(Coupon(today.plusDays(14), null, null, BigDecimal("3"), null)),
            emptyList(), emptyList(), now))
        check(share, CorporateKind.DIVIDEND, 30)
        check(share, CorporateKind.REPORT, 31,
            report(today), report(today.plusDays(1)), report(today.plusDays(2)), report(today.plusDays(3)),
            report(today.plusDays(4)), report(today.plusDays(14), 1), report(today.plusDays(14), 2), report(today.plusDays(15)))

        val input = analyticalSource(accounts, corporateCalendar(catalogue.values)).build(now)
        val text = render(input)
        val reports = text.lineSequence().filter { "публикация отчёта" in it }.toList()
        reports.size shouldBe 5
        reports.first() shouldContain "09.12.2026"
        reports.last() shouldContain "22.12.2026"
        reports.last() shouldContain "1-й квартал 2026"
        text shouldContain "Ещё 1: /calendar"
        text shouldContain "22.12.2026 купон BOND 3,00 ₽"
        input.sheet.facts.filter { it.metric == FactMetric.EVENT_DATE || it.metric == FactMetric.EVENT_AMOUNT }
            .map { it.dimension } shouldBe listOf("COUPON", "COUPON")
    }

    @Test
    fun `equal payments on one date preserve distinct record dates and sold subjects`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(
            stored(account(1), snapshot(1), mapOf(share to equity)),
            stored(account(2), snapshot(2, total = money("50"), positions = emptyList())),
        )
        history.save(previous.copy(accountId = 2))
        val payment = today.plusDays(10)
        check(share, CorporateKind.DIVIDEND, 40, dividend(payment = payment), dividend(today.plusDays(1), payment = payment))
        check(share, CorporateKind.REPORT, 41)

        val input = analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now)
        val payments = input.sheet.corporate!!.filter { it.role == "PAYMENT" }
        payments.map { it.date }.toSet() shouldBe setOf(payment)
        val byAccount = payments.groupBy { it.accountRef }
        for (rows in byAccount.values) {
            rows.map { it.values["record"] } shouldBe listOf("2026-12-08", "2026-12-09")
            rows.all { it.checkId == 40L && it.values["perShare"] == "10.000000000" } shouldBe true
        }
        val sold = byAccount.getValue("A2")
        sold.map { it.subject }.distinct().single()!!.startsWith("H") shouldBe true
        sold.map { it.values["basis"] }.toSet() shouldBe setOf("HISTORICAL")
        sold.map { it.values["quantity"] }.toSet() shouldBe setOf("5")
        sold.map { it.values["snapshotAt"] }.toSet() shouldBe setOf("2026-12-07T16:15:00Z")
        sold.map { it.values["estimatedAmount"] }.toSet() shouldBe setOf("50.000000000")
        sold.map { it.formula }.toSet() shouldBe setOf("Q * D")
        input.sheet.accounts.single { it.ref == "A2" }.holdings shouldBe emptyList()
        val text = render(input)
        text shouldContain "Сумма по счёту неизвестна: нет подтверждённого снимка за последний день покупки."
        text shouldContain "По графику Т-Банка. Дата зачисления на счёт может отличаться."
        text shouldContain "Оценка по счёту: 50,00 ₽ до налогов, по снимку за последний день покупки (07.12.2026 19:15 МСК)."
    }

    @Test
    fun `one immutable action set covers both accounts and corporate estimates in the same digest`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(1L, 2L).map { id ->
            history.save(previous.copy(accountId = id))
            stored(account(id), snapshot(id), mapOf(share to equity))
        }
        check(share, CorporateKind.DIVIDEND, 17, dividend(payment = today.plusDays(2)))
        check(share, CorporateKind.REPORT, 18)
        val split = ru.enzolu.invest.analytics.portfolio.InstrumentAction(share, share, today.utc(), 2, 1, "issuer")
        var loads = 0
        val analysis = PortfolioAnalysis(marketStore, ledger, history, InMemoryInstruments(), Clock.fixed(now, ZoneOffset.UTC),
            PolicySource { PolicyLoad.Loaded(loadedPolicy) }, OverridesSource { OverridesLoad.Loaded(emptyMap()) },
            instrumentActions = {
                loads++
                ru.enzolu.invest.analytics.portfolio.InstrumentActions(listOf(split))
            })
        val input = source(accounts, realAnalysis = analysis, corporateCalendar = corporateCalendar(listOf(equity))).build(now)
        loads shouldBe 1
        val payments = input.sheet.corporate!!.filter { it.role == "PAYMENT" }
        payments.size shouldBe 2
        payments.all { it.values["estimatedAmount"] == null && it.values["basis"] == "MOVEMENT" } shouldBe true
    }

    @Test
    fun `reconstructed payment archives real endpoints locally without inventing a cutoff observation`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        val anchor = previous.copy(tradingDate = today.minusDays(3), takenAt = now.minusSeconds(259200))
        history.save(anchor)
        check(share, CorporateKind.DIVIDEND, 17, dividend(payment = today.plusDays(2)))
        check(share, CorporateKind.REPORT, 18)
        val input = analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now)
        val values = input.sheet.corporate!!.single { it.role == "PAYMENT" }.values
        values["basis"] shouldBe "RECONSTRUCTED"
        values["quantity"] shouldBe "5"
        values["anchorAt"] shouldBe anchor.takenAt.toString()
        values["reconciledAt"] shouldBe now.toString()
        values["snapshotAt"] shouldBe null
        values["lastBuy"] shouldBe yesterday.toString()
        render(input) shouldContain "по операциям"
        input.modelRequest()!!.withoutCorporateContext() shouldBe
            analyticalSource(accounts).build(now).modelRequest()!!.withoutCorporateContext()
    }

    @Test
    fun `future last buy with a stale snapshot does not imply a missing historical snapshot`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), previous, mapOf(share to equity)))
        check(share, CorporateKind.DIVIDEND, 42, dividend(today.plusDays(2), today.plusDays(1), today.plusDays(10)))
        check(share, CorporateKind.REPORT, 43)

        val text = render(analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now))

        text shouldContain "Сумма по счёту неизвестна: нет актуального снимка счёта."
        text shouldNotContain "нет подтверждённого снимка за последний день покупки"
    }

    @Test
    fun `stale observations and failed checks leave dated evidence in one account note`() {
        val equity = corporateShare(share, "TEST")
        val other = corporateShare(otherShare, "OTHER")
        val accounts = listOf(
            stored(account(1), snapshot(1), mapOf(share to equity)),
            stored(account(2), snapshot(2, positions = listOf(position(otherShare))), mapOf(otherShare to other)),
        )
        closes("TEST", "89")
        val stale = now.minusSeconds(2 * 86400)
        check(share, CorporateKind.DIVIDEND, 50, dividend(), at = stale)
        check(share, CorporateKind.REPORT, 51, failure = CorporateFailure.UNAVAILABLE)
        check(otherShare, CorporateKind.DIVIDEND, 52)
        check(otherShare, CorporateKind.REPORT, 53)

        val input = analyticalSource(accounts, corporateCalendar(listOf(equity, other))).build(now)
        val evidence = input.sheet.corporate!!
        evidence.none { it.role == "ADJUSTED_CLOSE" } shouldBe true
        val expired = evidence.single { it.values["checkStatus"] == "STALE" }
        expired.accountRef shouldBe "A1"
        expired.checkId shouldBe 50L
        expired.date shouldBe stale.moscowDate()
        expired.checkedAt shouldBe stale
        evidence.single { it.values["checkStatus"] == "FAILED" }.checkId shouldBe 51L
        val text = render(input)
        val note = text.lineSequence().single { it.startsWith("Календарь по акциям неполный:") }
        note shouldContain "данные устарели (06.12.2026 19:15 МСК)"
        note shouldContain "проверка не удалась (08.12.2026 19:14 МСК)"
        text.substringAfter("(A2)</b>") shouldContain "В проверенных расписаниях нет записей о ближайших событиях по акциям."
        text.substringBefore("(A2)</b>") shouldNotContain "В проверенных расписаниях нет записей"
        text shouldNotContain "Проверено: ближайших событий по акциям нет."
        text shouldNotContain "После последнего дня покупки:"
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `rolled out cancellation is display evidence not a required check date`(hasCredit: Boolean) {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1, total = money("50"), positions = emptyList())))
        val key = CorporateKey(share, CorporateKind.DIVIDEND)
        val record = today.minusDays(91)
        val lastBuy = record.minusDays(1)
        history.save(previous.copy(tradingDate = lastBuy, takenAt = lastBuy.utc()))
        val original = dividend(record, lastBuy, today.minusDays(45))
        val cancelled = DividendRow(original.at, null, type = "Cancelled")
        val credited = dividend(today.minusDays(60), today.minusDays(61), today.minusDays(40))
        val current = if (hasCredit) listOf(credited) else emptyList()
        if (hasCredit) {
            ledger.saveAll(listOf(Operation("credit", 1, null, today.minusDays(38).utc(), OperationType.DIVIDEND,
                "", OperationState.EXECUTED, share, null, null, money("50"))))
        }
        val priorAt = now.minusSeconds(2 * 86400L)
        val detectedAt = now.minusSeconds(86400L)
        checks.append(CorporateCheck(key, EventWindow.of(priorAt.moscowDate(), key.kind), priorAt, priorAt,
            listOf(original) + current, id = 70))
        checks.append(CorporateCheck(key, EventWindow.of(detectedAt.moscowDate(), key.kind), detectedAt, detectedAt,
            listOf(cancelled) + current, id = 71))
        check(share, CorporateKind.DIVIDEND, 72, *current.toTypedArray())
        val calendar = corporateCalendar(listOf(equity))

        val view = calendar.read(accounts, now)
        val input = analyticalSource(accounts, calendar).build(now)
        val command = CorporateRenderer().render(CalendarPage.DIVIDEND_DETAILS, view)
        val sold = view.accounts.single()

        sold.revisions.map { it.revision.kind to it.revision.detected } shouldBe listOf(RevisionKind.CANCELLED to detectedAt)
        sold.dividends.map { it.row } shouldBe listOf(cancelled) + current
        command shouldContain "подтверждена отмена в расписании"
        render(input) shouldNotContain "Календарь по акциям неполный:"
        command shouldNotContain "проверен не весь период"
        sold.coverage shouldBe if (hasCredit) mapOf(key to CorporateCoverage.FRESH) else emptyMap()
        val checkEvidence = input.sheet.corporate.orEmpty().filter { it.role == "DIVIDEND_CHECK" }
        checkEvidence.map { it.checkId to it.values["checkStatus"] } shouldBe
            if (hasCredit) listOf(72L to "FRESH") else emptyList()
    }

    @Test
    fun `initial dividend conflict produces one dated note only for the account in scope`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(
            stored(account(1), snapshot(1), mapOf(share to equity)),
            stored(account(2), snapshot(2, total = money("50"), positions = emptyList())),
        )
        history.save(previous.copy(accountId = 2))
        val day = today.plusDays(2)
        val row = dividend(day, today.plusDays(1), today.plusDays(4))
        check(share, CorporateKind.DIVIDEND, 54, row, row.copy(amount = money("11")))
        check(share, CorporateKind.REPORT, 55)

        val input = analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now)
        val local = input.sheet.corporate!!

        val conflicts = local.filter { it.values["warningCode"] == "CONFLICT" }
        conflicts.map { it.accountRef to it.date } shouldBe listOf("A1" to day)
        conflicts.single().checkId shouldBe 54L
        conflicts.single().checkedAt shouldBe now.minusSeconds(60)
        local.none { it.role in setOf("LAST_BUY", "RECORD", "PAYMENT", "ADJUSTED_CLOSE") } shouldBe true
        val note = render(input).lineSequence().single { it.startsWith("Календарь по акциям неполный:") }
        note shouldContain "противоречивые или неоднозначные данные (08.12.2026 19:14 МСК)"
    }

    @Test
    fun `an empty batch after a disputed date shift does not certify an empty calendar`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        val initial = dividend(today.plusDays(2), today.plusDays(1), today.plusDays(5))
        val shiftAt = now.minusSeconds(120)
        check(share, CorporateKind.DIVIDEND, 56, initial, at = now.minusSeconds(180))
        check(share, CorporateKind.DIVIDEND, 57, initial.copy(at = today.plusDays(3).utc()), at = shiftAt)
        check(share, CorporateKind.DIVIDEND, 58)
        check(share, CorporateKind.REPORT, 59)

        val input = analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now)
        val text = render(input)

        text shouldNotContain "В проверенных расписаниях нет записей о ближайших событиях по акциям."
        text.lineSequence().count { it.startsWith("Календарь по акциям неполный:") } shouldBe 1
        val conflicts = input.sheet.corporate!!.filter { it.values["warningCode"] == "CONFLICT" }
        conflicts.map { it.date } shouldBe listOf(today.plusDays(2), today.plusDays(3))
        conflicts.map { it.values["detectedAt"] }.toSet() shouldBe setOf(shiftAt.toString())
        conflicts.map { it.checkId }.toSet() shouldBe setOf(58L)
    }

    @Test
    fun `older unresolved date shift survives empty checks after it leaves revision display`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(
            stored(account(1), snapshot(1), mapOf(share to equity)),
            stored(account(2), snapshot(2, total = money("50"), positions = emptyList())),
        )
        history.save(previous.copy(accountId = 2))
        val firstDay = today.plusDays(2)
        val nextDay = today.plusDays(3)
        val initial = dividend(firstDay, today.plusDays(1), today.plusDays(5))
        val key = CorporateKey(share, CorporateKind.DIVIDEND)
        val shiftAt = now.minusSeconds(16 * 86400L)
        fun observe(id: Long, at: Instant, rows: List<DividendRow>) = checks.append(
            CorporateCheck(key, EventWindow.of(at.moscowDate(), key.kind), at, at, rows, id = id),
        )
        observe(65, shiftAt.minusSeconds(86400), listOf(initial))
        observe(66, shiftAt, listOf(initial.copy(at = nextDay.utc())))
        observe(67, now.minusSeconds(15 * 86400L), emptyList())
        observe(68, now.minusSeconds(60), emptyList())
        check(share, CorporateKind.REPORT, 69)
        val calendar = corporateCalendar(listOf(equity))

        val view = calendar.read(accounts, now)
        val input = analyticalSource(accounts, calendar).build(now)
        val conflicts = input.sheet.corporate!!.filter { it.values["warningCode"] == "CONFLICT" }

        view.accounts.all { it.revisions.isEmpty() && it.timeline.isEmpty() } shouldBe true
        conflicts.map { it.accountRef to it.date } shouldBe listOf("A1" to firstDay, "A1" to nextDay)
        conflicts.map { it.values["detectedAt"] }.toSet() shouldBe setOf(shiftAt.toString())
        conflicts.map { it.checkId }.toSet() shouldBe setOf(68L)
        val text = render(input)
        val holder = text.substringAfter("(A1)</b>").substringBefore("(A2)</b>")
        val sold = text.substringAfter("(A2)</b>").substringBefore("<b>Политика")
        holder shouldNotContain "В проверенных расписаниях нет записей о ближайших событиях по акциям."
        holder.lineSequence().count { it.startsWith("Календарь по акциям неполный:") } shouldBe 1
        sold shouldNotContain "противоречивые или неоднозначные данные"
    }

    @Test
    fun `payment date crossing Moscow midnight preserves source timestamps without a cash row`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        val record = today.plusDays(2)
        val crossing = Instant.parse("2026-12-16T22:00:00Z")
        val row = dividend(record, today.plusDays(1)).copy(payment = crossing)
        val detectedAt = now.minusSeconds(120)
        check(share, CorporateKind.DIVIDEND, 62, row, at = detectedAt)
        check(share, CorporateKind.REPORT, 63)
        val source = analyticalSource(accounts, corporateCalendar(listOf(equity)))

        val input = source.build(now)
        val local = input.sheet.corporate!!
        val diagnostics = local.filter { it.values["warningCode"] == "DATE_MISMATCH" }
        diagnostics.map { it.accountRef to it.date } shouldBe listOf("A1" to record)
        val diagnostic = diagnostics.single()
        diagnostic.checkId shouldBe 62L
        diagnostic.values["dateField"] shouldBe "PAYMENT"
        diagnostic.values["detectedAt"] shouldBe detectedAt.toString()
        diagnostic.values["sourceAt"] shouldBe crossing.toString()
        diagnostic.values["utcDate"] shouldBe "2026-12-16"
        diagnostic.values["moscowDate"] shouldBe "2026-12-17"
        local.none { it.role == "PAYMENT" } shouldBe true
        render(input).lineSequence().count { it.startsWith("Календарь по акциям неполный:") } shouldBe 1

        check(share, CorporateKind.DIVIDEND, 64, row.copy(payment = today.plusDays(8).utc()))
        val resolved = source.build(now)
        resolved.sheet.corporate!!.none { it.values["warningCode"] == "DATE_MISMATCH" } shouldBe true
        render(resolved) shouldNotContain "Календарь по акциям неполный:"
    }

    @Test
    fun `corporate read failure preserves market and portfolio projection`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        closes("TEST", "89")
        checks.fail = true
        val input = analyticalSource(accounts, corporateCalendar(listOf(equity))).build(now)
        val base = analyticalSource(accounts).build(now)

        input.modelRequest()!!.withoutCorporateContext() shouldBe base.modelRequest()!!.withoutCorporateContext()
        input.sheet.copy(corporate = null) shouldBe base.sheet
        input.sheet.corporate!!.single().values["warningCode"] shouldBe "READ_FAILED"
        val text = render(input)
        text.lineSequence().count { it.startsWith("Календарь по акциям неполный:") } shouldBe 1
        text shouldContain "TEST -11,0 %"
        text shouldNotContain "internal repository detail"
    }

    @Test
    fun `recovery sends persisted corporate HTML without rebuilding or reading the calendar`() {
        val equity = corporateShare(share, "TEST")
        val accounts = listOf(stored(account(1), snapshot(1), mapOf(share to equity)))
        closes("TEST", "89")
        check(share, CorporateKind.DIVIDEND, 60, dividend())
        check(share, CorporateKind.REPORT, 61)
        val build = analyticalSource(accounts, corporateCalendar(listOf(equity)))
        val fixture = DigestRunFixture().apply {
            this.build = build::build
            renderWith = null
            sender = { html -> sent += html; SendOutcome.RetryAfter(20) }
        }

        fixture.runner().manual("1".repeat(64)) shouldBe RunReply.Waiting
        val first = fixture.store.parts.single().html
        first shouldContain "С учётом дивиденда: −1,00 %"
        fixture.store.archives.single().facts.corporate!!.any { it.checkId == 60L } shouldBe true
        val reads = checks.readAt.toList()
        checks.fail = true
        fixture.now = fixture.now.plusSeconds(25)
        fixture.sender = { html -> fixture.sent += html; SendOutcome.Accepted(7) }
        fixture.runner().recover()

        fixture.sent shouldBe listOf(first, first)
        fixture.store.parts.single().html shouldBe first
        checks.readAt shouldBe reads
    }

    private fun closes(ticker: String, close: String) = marketStore.bars.saveAll(listOf(
        DailyBar(ticker, "TQBR", yesterday, BigDecimal("100"), QuoteUnit.CURRENCY, null),
        DailyBar(ticker, "TQBR", today, BigDecimal(close), QuoteUnit.CURRENCY, null),
    ))

    @Test
    fun `a missing intermediate session cannot be described as a daily move`() {
        marketStore.bars.saveAll(listOf(
            DailyBar("SAME", "TQBR", today.minusDays(4), BigDecimal("100"), QuoteUnit.CURRENCY, null),
            DailyBar("SAME", "TQBR", today, BigDecimal("80"), QuoteUnit.CURRENCY, null),
        ))
        analytical().modelRequest()!!.facts.none { it.metric == FactMetric.CLOSE_CHANGE } shouldBe true
    }

    private fun performanceReports(input: DigestInput): List<String> = listOf(
        DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n"),
        PortfolioReport(PortfolioRenderer())
            .render(input.analyses.values.toList(), stale = false),
    )

    @Test
    fun `recovered period stays in archive while last confirmed interval remains eligible`() {
        val first = snapshot(1, today.minusDays(6), total = money("1200"), cash = money("40"),
            positions = listOf(position(value = "1160", price = money("232"))), takenAt = now.minusSeconds(6 * 86400L))
            .copy(totalValueObserved = false, cashObserved = false, operationsSynced = false)
        history.flags = SnapshotFlags(first.takenAt.plusSeconds(5), now)
        history.save(first)
        history.save(previous.copy(operationsSynced = false))
        ledger.saveAll(listOf(flow("deposit", first.takenAt.plusSeconds(1), "30"),
            flow("withdraw", previous.takenAt, "-20").copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_OUT_MULTI")))
        marketStore.bars.saveAll(listOf(first.tradingDate, today).map { DailyBar("MCFTR", "RTSI", it, BigDecimal.TEN, QuoteUnit.POINTS, null) })
        val input = analytical(snapshot(1, total = money("900.36"), positions = listOf(position(value = "850.36", price = money("170.072")))))
        val facts = input.sheet.facts
        facts.single { it.metric == FactMetric.TWR_FROM }.value shouldBe FactValue.Day(first.tradingDate)
        facts.single { it.metric == FactMetric.TWR }.dimension shouldBe "RECOVERED"
        val result = facts.single { it.metric == FactMetric.LOCAL_PERIOD_PROFIT }
        (result.value as FactValue.Decimal).amount.compareTo(BigDecimal("-309.64")) shouldBe 0
        val projected = input.modelRequest()!!.facts
        projected.none { it.metric.localOnly || it.metric in setOf(FactMetric.TWR, FactMetric.TWR_FROM, FactMetric.MCFTR_RETURN,
            FactMetric.POLICY_RETURN, FactMetric.MAX_DRAWDOWN, FactMetric.CURRENT_DRAWDOWN) } shouldBe true
        projected.single { it.metric == FactMetric.COMPARISON_FROM }.value shouldBe FactValue.Day(yesterday)
        performanceReports(input).forEach { text ->
            text shouldContain "02.12.2026 → 08.12.2026"
            text shouldContain "История частично восстановлена"
            text shouldContain "Есть торговые дни без снимков"
            text shouldContain "TWR приблизительный: переводы учтены на момент следующего снимка."
            text shouldContain "Финансовый результат: -309,64 ₽"
            text shouldContain "Пополнения: 30,00 ₽ · выводы: 20,00 ₽ · чистый поток: +10,00 ₽"
            text shouldContain "С предыдущего снимка"
            text shouldContain "без переводов: +0,36 ₽ · доходность +0,04 %"
            text shouldContain "по восстановленной истории"
        }
    }

    @Test
    fun `confirmed totals do not imply exact TWR when a transfer falls between observations`() {
        history.save(previous.copy(tradingDate = today.minusDays(4), takenAt = now.minusSeconds(4 * 86400L)))
        performanceReports(analytical()).forEach { text ->
            text shouldContain "Есть торговые дни без снимков"
            text shouldNotContain "TWR приблизительный"
        }
        ledger.saveAll(listOf(flow("deposit", now.minusSeconds(86400), "50")))
        val current = snapshot(1, total = money("1100"), cash = money("100"))
        performanceReports(analytical(current)).forEach { text ->
            text shouldContain "Данные подтверждены."
            text shouldContain "TWR приблизительный: переводы учтены на момент следующего снимка."
            text shouldContain "Финансовый результат: +150,00 ₽"
        }
    }

    @Test
    fun `an unobserved recovered baseline cannot supply provider changes or contribution`() {
        history.flags = SnapshotFlags(now, now)
        history.save(previous.copy(operationsSynced = false, totalValueObserved = false, cashObserved = false))
        val input = analytical()
        input.sheet.facts.any { it.metric == FactMetric.TWR } shouldBe true
        input.modelRequest()!!.facts.none { it.metric in setOf(FactMetric.VALUE_CHANGE, FactMetric.TWR,
            FactMetric.COMPARISON_FROM, FactMetric.NET_EXTERNAL_FLOW, FactMetric.FLOW_ADJUSTED_CHANGE,
            FactMetric.PRICE_CONTRIBUTION) || it.metric.localOnly } shouldBe true
    }

    @Test
    fun `confirmed results separate raw movement from investment performance and show small losses`() {
        history.save(previous)
        ledger.saveAll(listOf(flow("transfer", now, "10")))
        val input = analytical(snapshot(1, total = money("909.64"), cash = money("60"),
            positions = listOf(position(value = "849.64", price = money("169.928")))))
        performanceReports(input).forEach { text ->
            text shouldContain "Данные подтверждены"
            text shouldContain "TWR: -0,04 %"
            text shouldContain "Изменение стоимости: +9,64 ₽"
            text shouldContain "без переводов: -0,36 ₽ · доходность -0,04 %"
            text shouldNotContain "восстановлена"
        }
        val id = input.modelRequest()!!.facts.single { it.metric == FactMetric.TWR }.id
        val statement = EvidenceStatement("Доходность [$id]", listOf(id))
        val comment = Commentary.Valid(DecisionSet(false, listOf(statement), emptyList(), emptyList()))
        DailyDigestRenderer().render(input, DigestRole.PREVIEW, comment).joinToString("\n") shouldContain "Доходность -0,04 %"
    }

    @Test
    fun `returns use observed suffix and benchmarks require both matching closes`() {
        history.save(previous.copy(tradingDate = today.minusDays(4), takenAt = now.minusSeconds(345600), totalValueObserved = false))
        history.save(previous)
        fun bar(code: String, board: String, date: LocalDate, value: String) =
            DailyBar(code, board, date, BigDecimal(value), QuoteUnit.POINTS, null)
        marketStore.keyRates.saveAll(listOf(KeyRate(yesterday, BigDecimal("12"))))
        marketStore.bars.saveAll(listOf(bar("MCFTR", "RTSI", yesterday, "100"), bar("RGBITR", "SNDX", yesterday, "200")))
        fun metrics() = analytical().modelRequest()!!.facts.associate { it.metric to it.value }
        val incomplete = metrics()
        incomplete[FactMetric.TWR_FROM] shouldBe FactValue.Day(yesterday)
        incomplete[FactMetric.MCFTR_RETURN] shouldBe null
        incomplete[FactMetric.POLICY_RETURN] shouldBe null
        marketStore.bars.saveAll(listOf(bar("MCFTR", "RTSI", today, "90"), bar("RGBITR", "SNDX", today, "202")))
        val result = metrics()
        (result[FactMetric.MCFTR_RETURN] as FactValue.Decimal).amount.compareTo(BigDecimal("-0.1")) shouldBe 0
        (result[FactMetric.POLICY_RETURN] as FactValue.Decimal).amount.signum() shouldBe -1
        (result[FactMetric.CURRENT_DRAWDOWN] as FactValue.Decimal).amount.signum() shouldBe 0
        val text = DailyDigestRenderer().render(analytical(), DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")
        text shouldContain "MCFTR -10,00 %"
        text shouldContain "бенчмарк политики"
        text shouldContain "просадка"
    }

    @Test
    fun `bond scenario and scheduled coupon are dated and stay available without commentary`() {
        val bond = instrument(share, "BOND").copy(type = InstrumentType.BOND, classCode = "TQCB", nominal = money("200"))
        val schedule = BondSchedule("BOND", rub, listOf(Coupon(today.plusDays(5), null, null, BigDecimal("3"), null)),
            listOf(Amortization(today.plusYears(1), BigDecimal("200"), true)), emptyList(), now)
        fun digest() = analytical(snapshot(1, positions = listOf(position(accrued = money("0")))), mapOf(share to bond))
        fun text(input: DigestInput) = DailyDigestRenderer().render(input, DigestRole.PREVIEW,
            Commentary.Absent(NoCommentary.INVALID_RESPONSE)).joinToString("\n")
        text(digest()) shouldContain "Процентный риск: нет данных"
        marketStore.bondSchedules.upsert(schedule)
        val result = digest()
        val facts = result.modelRequest()!!.facts
        val amount = facts.single { it.metric == FactMetric.EVENT_AMOUNT }
        amount.instrumentRef shouldBe "I1"
        amount.dimension shouldBe "COUPON"
        (amount.value as FactValue.Decimal).amount.compareTo(BigDecimal("15")) shouldBe 0
        facts.single { it.metric == FactMetric.EVENT_DATE }.value shouldBe FactValue.Day(today.plusDays(5))
        (facts.single { it.metric == FactMetric.RATE_UP_1PP }.value as FactValue.Decimal).amount.signum() shouldBe -1
        text(result) shouldContain "13.12.2026 купон BOND 15,00 ₽"
        text(result) shouldContain "+1 п.п."
        marketStore.bondSchedules.upsert(schedule.copy(fetchedAt = now.plusSeconds(1)))
        digest().modelRequest()!!.facts.none { it.metric in setOf(FactMetric.RATE_UP_1PP, FactMetric.EVENT_DATE, FactMetric.EVENT_AMOUNT) } shouldBe true
    }

    @Test
    fun `digest omits full position list and directs reader to detailed reports`() {
        val html = DailyDigestRenderer().render(analytical(), DigestRole.PREVIEW,
            Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")
        html shouldNotContain "5 шт"
        html shouldContain "/portfolio"
        html shouldContain "/market"
    }

    @Test
    fun `compares only observed snapshots and nets executed transfers in the exact time interval`() {
        history.save(previous)
        ledger.saveAll(listOf(flow("before", previous.takenAt, "55"), flow("in", now.minusSeconds(30), "120"),
            flow("out", now, "-20").copy(type = OperationType.OTHER,
                rawType = "OPERATION_TYPE_OUT_MULTI"), flow("late", now.plusSeconds(1), "300"),
            flow("cancel", now, "999").copy(state = OperationState.CANCELED)))
        val input = analytical()
        val facts = input.modelRequest()!!.facts
        fun amount(name: FactMetric) = (facts.single { it.metric == name }.value as FactValue.Decimal).amount
        amount(FactMetric.VALUE_CHANGE).compareTo(BigDecimal("150")) shouldBe 0
        amount(FactMetric.NET_EXTERNAL_FLOW).compareTo(BigDecimal("100")) shouldBe 0
        amount(FactMetric.FLOW_ADJUSTED_CHANGE).compareTo(BigDecimal("50")) shouldBe 0
        amount(FactMetric.PRICE_CONTRIBUTION).compareTo(BigDecimal("150")) shouldBe 0
        amount(FactMetric.TWR).setScale(5, java.math.RoundingMode.HALF_EVEN) shouldBe BigDecimal("0.05556")
        amount(FactMetric.CASH_SHARE).setScale(5, java.math.RoundingMode.HALF_EVEN) shouldBe BigDecimal("0.04762")
        facts.any { it.metric == FactMetric.OUTSIDE_BAND && it.dimension == "SHARES" } shouldBe true
        facts.any { it.metric == FactMetric.COMPARISON_FROM && it.value == FactValue.Day(yesterday) } shouldBe true
        facts.filter { it.source == FactSource.CALC }.all { fact -> fact.inputs.all { id -> input.sheet.facts.any { it.id == id } } } shouldBe true
        facts.none { it.metric.localOnly } shouldBe true
        val html = DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.PROVIDER_FAILED)).joinToString("\n")
        html shouldContain "07.12.2026"
        html shouldContain "+150,00 ₽"
        html shouldContain "+50,00 ₽"
        html shouldContain "TWR"
        html shouldContain "4,8 %"
        html shouldContain "вклад цены"
    }

    @Test
    fun `unknown or out of order baseline is not evidence of unchanged value`() {
        for (invalid in listOf(previous.copy(totalValueObserved = false), previous.copy(takenAt = now.plusSeconds(1)),
            previous.copy(totalValue = money("900", usd)))) {
            history.save(invalid)
            val input = analytical()
            input.modelRequest()!!.facts.none { it.metric in setOf(FactMetric.VALUE_CHANGE, FactMetric.TWR, FactMetric.PRICE_CONTRIBUTION) } shouldBe true
            DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
                .joinToString("\n") shouldContain "Нет сопоставимого снимка"
        }
    }

    @Test
    fun `missing operation window never implies no transfers or trades`() {
        history.save(previous)
        val input = analytical(snapshot(1).copy(operationsSynced = false))
        val metrics = input.modelRequest()!!.facts.map { it.metric }
        (FactMetric.VALUE_CHANGE in metrics) shouldBe true
        metrics.none { it in setOf(FactMetric.NET_EXTERNAL_FLOW, FactMetric.PRICE_CONTRIBUTION, FactMetric.TWR) } shouldBe true
        DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED))
            .joinToString("\n") shouldContain "операции не загружены"
    }

    @Test
    fun `foreign transfers and round trips cannot become investment return or price contribution`() {
        history.save(previous)
        ledger.saveAll(listOf(flow("foreign", now, "10").copy(amount = money("10", usd)),
            flow("trade", now.minusSeconds(1), "-200").copy(type = OperationType.BUY, instrumentUid = share),
            flow("exit", now, "200").copy(type = OperationType.SELL, instrumentUid = share)))
        val metrics = analytical().modelRequest()!!.facts.map { it.metric }
        (FactMetric.VALUE_CHANGE in metrics) shouldBe true
        metrics.none { it in setOf(FactMetric.FLOW_ADJUSTED_CHANGE, FactMetric.NET_EXTERNAL_FLOW, FactMetric.PRICE_CONTRIBUTION, FactMetric.TWR) } shouldBe true
    }

    @Test
    fun `only consecutive fresh main session moves enter the model with instrument evidence`() {
        fun bar(day: LocalDate, close: String) = DailyBar("SAME", "TQBR", day,
            BigDecimal(close), QuoteUnit.CURRENCY, null)
        marketStore.bars.saveAll(listOf(bar(yesterday.minusDays(4), "100"), bar(yesterday, "90")))
        analytical().modelRequest()!!.facts.none { it.metric == FactMetric.CLOSE_CHANGE } shouldBe true
        marketStore.bars.saveAll(listOf(bar(today, "81")))
        val input = analytical()
        val move = input.modelRequest()!!.facts.single { it.metric == FactMetric.CLOSE_CHANGE }
        move.instrumentRef shouldBe "I1"
        move.accountRef shouldBe "A1"
        move.date shouldBe today
        (move.value as FactValue.Decimal).amount.compareTo(BigDecimal("-0.1")) shouldBe 0
        val text = DailyDigestRenderer().render(input, DigestRole.PREVIEW, Commentary.Absent(NoCommentary.DISABLED)).joinToString("\n")
        text shouldContain "SAME -10,0 %"
        text shouldContain "08.12.2026"
    }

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
    fun `current weekly fundamentals become scoped PE valuation facts`() {
        val sample = FundamentalSample(share, now.minusSeconds(60), AssetFigures(
            "asset-share", mapOf(Ttm.REVENUE to money("1000"), Ttm.PROFIT to money("100")), BigDecimal("8.5"),
        ))
        val fundamentals = object : FundamentalsHistory {
            override fun append(sample: FundamentalSample) = true
            override fun recent(uids: Set<InstrumentUid>, at: Instant) = mapOf(share to listOf(sample))
        }

        val input = source(listOf(stored(account(1), snapshot(1))), fundamentalsHistory = fundamentals).build(now)

        val fact = input.sheet.facts.single { it.metric.name == "PE_RATIO" }
        fact.instrumentRef shouldBe "I1"
        fact.accountRef shouldBe "A1"
        fact.value shouldBe FactValue.Decimal(BigDecimal("8.5"), FactUnit.RATIO)
        fact.date shouldBe now.atZone(java.time.ZoneId.of("Europe/Moscow")).toLocalDate()
        fact.observedAt shouldBe now
        fact.fetchedAt shouldBe sample.checkedAt
        input.modelRequest()!!.facts.any { it.id == fact.id } shouldBe true
    }

    @Test
    fun `current weekly dividend yield becomes scoped share valuation fact`() {
        val sample = FundamentalSample(share, now.minusSeconds(60), AssetFigures(
            "asset-share", mapOf(Ttm.REVENUE to money("1000"), Ttm.PROFIT to money("100")), null,
            BigDecimal("6.25"),
        ))
        val fundamentals = object : FundamentalsHistory {
            override fun append(sample: FundamentalSample) = true
            override fun recent(uids: Set<InstrumentUid>, at: Instant) = mapOf(share to listOf(sample))
        }

        val input = source(listOf(stored(account(1), snapshot(1))), fundamentalsHistory = fundamentals).build(now)

        val fact = input.sheet.facts.single { it.metric == FactMetric.DIVIDEND_YIELD }
        fact.instrumentRef shouldBe "I1"
        fact.accountRef shouldBe "A1"
        fact.value shouldBe FactValue.Decimal(BigDecimal("6.25"), FactUnit.PERCENT)
        fact.fetchedAt shouldBe sample.checkedAt
        input.modelRequest()!!.facts.any { it.id == fact.id } shouldBe true
    }

    @Test
    fun `current weekly consensus becomes scoped estimate facts`() {
        val forecast = ConsensusForecast(share, now.minusSeconds(60), today.plusDays(180), rub,
            "125.5".toBigDecimal(), "100".toBigDecimal(), "150".toBigDecimal(), 3, 2, 1, 1)
        val sample = FundamentalSample(share, now.minusSeconds(30), AssetFigures(
            "asset-share", mapOf(Ttm.REVENUE to money("1000"), Ttm.PROFIT to money("100")), null, null, forecast,
        ))
        val fundamentals = object : FundamentalsHistory {
            override fun append(sample: FundamentalSample) = true
            override fun recent(uids: Set<InstrumentUid>, at: Instant) = mapOf(share to listOf(sample))
        }

        val input = source(listOf(stored(account(1), snapshot(1))), fundamentalsHistory = fundamentals).build(now)

        val facts = input.sheet.facts.filter { it.metric.name.startsWith("CONSENSUS_") }
        facts.map { it.metric } shouldBe listOf(
            FactMetric.CONSENSUS_BUY_COUNT, FactMetric.CONSENSUS_HOLD_COUNT, FactMetric.CONSENSUS_RECOMMENDATION,
            FactMetric.CONSENSUS_SELL_COUNT, FactMetric.CONSENSUS_TARGET_HIGH, FactMetric.CONSENSUS_TARGET_LOW,
            FactMetric.CONSENSUS_TARGET_PRICE,
        )
        facts.forEach {
            it.instrumentRef shouldBe "I1"
            it.accountRef shouldBe "A1"
            it.source shouldBe FactSource.TINVEST
            it.fetchedAt shouldBe sample.checkedAt
            it.date shouldBe today
        }
        input.modelRequest()!!.facts.map { it.metric }.count { it.name.startsWith("CONSENSUS_") } shouldBe 7
    }

    @Test
    fun `stale or nonpositive weekly fundamentals do not become PE facts`() {
        val stale = FundamentalSample(share, now.minusSeconds(8 * 24 * 60 * 60), AssetFigures(
            "asset-share", mapOf(Ttm.REVENUE to money("1000"), Ttm.PROFIT to money("100")), BigDecimal("8.5"),
        ))
        val nonpositive = FundamentalSample(otherShare, now.minusSeconds(60), AssetFigures(
            "asset-other", mapOf(Ttm.REVENUE to money("1000"), Ttm.PROFIT to money("100")), BigDecimal.ZERO,
        ))
        val fundamentals = object : FundamentalsHistory {
            override fun append(sample: FundamentalSample) = true
            override fun recent(uids: Set<InstrumentUid>, at: Instant) = mapOf(
                share to listOf(stale), otherShare to listOf(nonpositive),
            )
        }
        val current = snapshot(1, positions = listOf(position(share), position(otherShare)))
        val input = source(
            listOf(stored(account(1), current, mapOf(share to instrument(share), otherShare to instrument(otherShare)))),
            fundamentalsHistory = fundamentals,
        ).build(now)

        input.sheet.facts.none { it.metric == FactMetric.PE_RATIO } shouldBe true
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

    @Test
    fun `accepted outside candidate enters local pro forma and official recommendation`() {
        val base = analytical(snapshot(1, total = money("105000"), cash = money("105000"), positions = emptyList()))
        val accountRef = base.analyses.keys.single()
        val candidateUid = InstrumentUid("uid-candidate")
        val candidateRef = "I-CANDIDATE"
        val candidateInstrument = Instrument(candidateUid, "FIGI-CANDIDATE", "CAND", "TQBR", "RU000CANDIDATE",
            InstrumentType.SHARE, "Candidate", "financial", 1, rub, null, emptySet(), "EMITTER-CAND", now)
        val candidateProfile = ProfileBuilder.build(candidateInstrument,
            ru.enzolu.invest.domain.market.SecurityInfo("CAND", "EMITTER-CAND", null, null, false, false, now,
                "common_share", qualifiedOnly = false), null, null, now)
            .copy(averageTradedValue20 = BigDecimal("100000000"))
        val benchmark = ru.enzolu.invest.domain.digest.Fact("F900003", FactMetric.INDEX_CLOSE,
            FactValue.Decimal(BigDecimal("4000"), FactUnit.POINTS), FactSource.MOEX_ISS, today, dimension = "MCFTR")
        val pe = ru.enzolu.invest.domain.digest.Fact("F900001", FactMetric.PE_RATIO,
            FactValue.Decimal(BigDecimal("8"), FactUnit.RATIO), FactSource.TINVEST, today,
            accountRef = accountRef, instrumentRef = candidateRef)
        val quote = ru.enzolu.invest.domain.digest.Fact("F900002", FactMetric.CLOSE_TO,
            FactValue.Decimal(BigDecimal("100"), FactUnit.RUB_PER_UNIT, rub), FactSource.MOEX_ISS, today,
            accountRef = accountRef, instrumentRef = candidateRef)
        val request = ru.enzolu.invest.domain.digest.DecisionRequest(
            listOf(pe, quote, benchmark), mapOf(candidateRef to "CAND"),
            ru.enzolu.invest.domain.digest.PolicyContext(loadedPolicy.status, loadedPolicy.strategic.allocation,
                loadedPolicy.strategic.maxDrawdownAlert),
            candidateInstrumentRefs = setOf(candidateRef),
        )
        fun statement(text: String, id: String) = EvidenceStatement("$text [$id]", listOf(id))
        val idea = TradeIdea(accountRef, candidateRef, ru.enzolu.invest.domain.policy.TradeSide.BUY, 1,
            BigDecimal("300"), ru.enzolu.invest.domain.policy.Confidence.HIGH, today.plusDays(30), 180,
            statement("Компания прибыльна", "F900001"), statement("Оценка ниже порога", "F900001"),
            statement("Цена подтверждена", "F900002"), statement("Цена может снизиться", "F900002"),
            statement("Отчётность требует обновления", "F900001"))
        val context = CandidateBuyContext(
            CandidateBuyBinding(candidateUid, 1, accountRef, "CAND", setOf("F900001", "F900002"), candidateRef),
            CandidatePromotionEvidence(true, true, true, true, true, false), candidateInstrument, candidateProfile,
            BigDecimal("50"), benchmark, mapOf(
                "F900001" to TradeEvidence(today, valuation = true), "F900002" to TradeEvidence(today),
                "F900003" to TradeEvidence(today),
            ),
        )
        val full = context.copy(priceRub = BigDecimal("100.00"), facts = listOf(pe, quote))
        fun project(row: CandidateBuyContext, status: PolicyStatus = PolicyStatus.APPROVED, at: Instant = now) =
            requireNotNull(base.copy(policy = loadedPolicy.copy(status = status),
                sheet = base.sheet.copy(commentaryAllowed = true, capturedAt = at))
                .withCandidateBuyContexts(mapOf(candidateRef to row)).modelRequest())
        project(full).candidateInstrumentRefs shouldBe setOf(candidateRef)
        project(full).instrumentTypes[candidateRef] shouldBe InstrumentType.SHARE
        project(full.copy(priceRub = BigDecimal("50"))).instrumentTypes[candidateRef] shouldBe null
        project(full.copy(priceRub = BigDecimal("50"))).candidateInstrumentRefs shouldBe emptySet()
        project(full.copy(facts = listOf(pe, quote.copy(value = FactValue.Decimal(BigDecimal("100"), FactUnit.PERCENT)))))
            .candidateInstrumentRefs shouldBe emptySet()
        val previous = full.copy(facts = listOf(pe, quote.copy(date = today.minusDays(1))))
        project(previous, at = now.minusSeconds(3600)).candidateInstrumentRefs shouldBe setOf(candidateRef)
        project(previous).candidateInstrumentRefs shouldBe emptySet()
        project(previous).instrumentCodes[candidateRef] shouldBe "CAND"
        val sunday = today.plusDays(5)
        val weekend = base.copy(policy = loadedPolicy, sheet = base.sheet.copy(date = sunday,
            capturedAt = now.plusSeconds(5 * 86400), commentaryAllowed = true,
            accounts = base.sheet.accounts.map { it.copy(snapshotDate = sunday) }))
        val fridayQuote = full.copy(facts = listOf(pe.copy(date = sunday), quote.copy(date = sunday.minusDays(2))))
        weekend.withCandidateBuyContexts(mapOf(candidateRef to fridayQuote)).modelRequest()!!.candidateInstrumentRefs shouldBe
            setOf(candidateRef)
        val monday = sunday.plusDays(1)
        val mondayAt = now.plusSeconds(6 * 86400 - 3600)
        val beforeClose = weekend.copy(sheet = weekend.sheet.copy(date = monday, capturedAt = mondayAt,
            accounts = weekend.sheet.accounts.map { it.copy(snapshotDate = monday) }))
            .withCandidateBuyContexts(mapOf(candidateRef to fridayQuote))
        val row = ru.enzolu.invest.digest.review.ReviewCandidateBuilder().build(
            ru.enzolu.invest.domain.review.ReviewRequest(mondayAt), beforeClose).single()
        row.coverage shouldBe ru.enzolu.invest.domain.review.ReviewCoverage.VERIFIED
        fun withSample(age: Long) = beforeClose.withCandidateBuyContexts(mapOf(candidateRef to
            fridayQuote.copy(facts = listOf(pe.copy(date = monday.minusDays(age)), quote.copy(date = monday.minusDays(3))))))
        withSample(7).modelRequest()!!.candidateInstrumentRefs shouldBe setOf(candidateRef)
        withSample(8).modelRequest()!!.candidateInstrumentRefs shouldBe emptySet()
        withSample(-1).modelRequest()!!.candidateInstrumentRefs shouldBe emptySet()
        ru.enzolu.invest.digest.review.ReviewCandidateBuilder().build(
            ru.enzolu.invest.domain.review.ReviewRequest(mondayAt), withSample(7)).single().coverage shouldBe
            ru.enzolu.invest.domain.review.ReviewCoverage.VERIFIED
        val oldQuote = fridayQuote.copy(facts = listOf(pe.copy(date = sunday), quote.copy(date = sunday.minusDays(3))))
        weekend.withCandidateBuyContexts(mapOf(candidateRef to oldQuote)).modelRequest()!!.candidateInstrumentRefs shouldBe emptySet()
        project(full, PolicyStatus.DRAFT).candidateInstrumentRefs shouldBe emptySet()
        project(context).candidateInstrumentRefs shouldBe emptySet()
        project(full.copy(facts = listOf(pe))).candidateInstrumentRefs shouldBe emptySet()
        project(full.copy(binding = full.binding.copy(accountId = 42))).instrumentCodes.containsKey(candidateRef) shouldBe false
        base.withCandidateBuyContexts(mapOf(candidateRef to full,
            "CAND_2" to full.copy(binding = full.binding.copy(instrumentRef = "CAND_2"))))
            .candidateBuyContexts.isEmpty() shouldBe true

        fun assess(row: CandidateBuyContext, projected: ru.enzolu.invest.domain.digest.DecisionRequest) = base.copy(
            instrumentUids = base.instrumentUids + (candidateRef to candidateUid),
            candidateBuyContexts = mapOf(candidateRef to row),
        ).assessTrades(projected, Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
            .recommendations.single()
        assess(context, request).blocks shouldBe setOf("PRICE")
        assess(full.copy(priceRub = BigDecimal("50")), request).blocks shouldBe setOf("PRICE")
        val verified = quote.copy(value = FactValue.Decimal(BigDecimal("50"), FactUnit.RUB_PER_UNIT, rub))
        val result = assess(context.copy(facts = listOf(pe, verified)), request.copy(facts = listOf(pe, verified, benchmark)))
        result.blocks shouldBe emptySet()
        result.action shouldBe ru.enzolu.invest.domain.digest.Advice.BUY
        result.trade?.referenceRub shouldBe BigDecimal("50")

        val source = base.copy(sheet = base.sheet.copy(
            accounts = base.sheet.accounts.map { it.copy(factIds = emptyList()) },
            facts = listOf(benchmark), instruments = emptyList(),
        )).withCandidateBuyContexts(mapOf(candidateRef to context.copy(facts = listOf(pe, verified))))
        val projection = request.copy(facts = listOf(pe, verified, benchmark))
        val assessed = source.assessTrades(projection,
            Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        assessed.recommendations.single().blocks shouldBe emptySet()
        assessed.sheet.facts.map { it.id }.toSet() shouldBe setOf("F900001", "F900002", "F900003")
        assessed.instrumentUids[candidateRef] shouldBe candidateUid
        assessed.sheet.instruments.single { it.ref == candidateRef }.code shouldBe "CAND"
        source.sheet.facts shouldBe listOf(benchmark)
        // The same security can be screened for both accounts while only one proposal is issued.
        val otherRef = "I-SECOND"
        val otherPe = pe.copy(id = "F900007", accountRef = "A2", instrumentRef = otherRef)
        val second = context.copy(
            binding = context.binding.copy(accountId = 2L, accountRef = "A2", instrumentRef = otherRef,
                evidenceIds = setOf(otherPe.id)), facts = listOf(otherPe),
        )
        val both = source.copy(
            accountRefsById = source.accountRefsById + (2L to "A2"),
            sheet = source.sheet.copy(accounts = source.sheet.accounts + source.sheet.accounts.single().copy(ref = "A2")),
        ).withCandidateBuyContexts(source.candidateBuyContexts + (otherRef to second))
        val scoped = both.assessTrades(projection.copy(facts = projection.facts + otherPe,
            instrumentCodes = projection.instrumentCodes + (otherRef to "CAND")),
            Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        scoped.instrumentUids shouldBe assessed.instrumentUids
        scoped.sheet.facts shouldBe assessed.sheet.facts
        val alias = source.copy(instrumentUids = mapOf("HELD" to candidateUid))
            .assessTrades(projection, Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        alias.instrumentUids shouldBe mapOf("HELD" to candidateUid)
        alias.recommendations shouldBe emptyList()
        val otherFact = benchmark.copy(id = verified.id, dimension = "RGBITR")
        val conflicting = source.copy(sheet = source.sheet.copy(facts = source.sheet.facts + otherFact))
        val refused = conflicting.assessTrades(projection,
            Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        refused.sheet shouldBe conflicting.sheet
        refused.recommendations shouldBe emptyList()
        refused.instrumentUids[candidateRef] shouldBe null
        refused.recommendationConflicts.single().contains("CAND") shouldBe true
        val duplicate = source.assessTrades(projection.copy(facts = projection.facts + verified),
            Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        duplicate.sheet shouldBe source.sheet
        duplicate.recommendations shouldBe emptyList()
        val candidate = ru.enzolu.invest.digest.review.ReviewCandidateBuilder().build(
            ru.enzolu.invest.domain.review.ReviewRequest(now), source,
        ).single().copy(attributes = mapOf("proposedLots" to "1", "checkPrice" to "99"))
        val larger = source.assessTrades(projection, Commentary.Valid(DecisionSet(false, emptyList(), emptyList(),
            emptyList(), listOf(idea.copy(lots = 3)))))
        val terms = requireNotNull(larger.recommendations.single().trade)
        terms.lots shouldBe 3
        val sized = larger.forCheck(candidate, TradeSide.BUY)
        sized.attributes["proposedLots"] shouldBe "3"
        sized.attributes["checkPrice"] shouldBe "50"
        larger.forCheck(candidate, TradeSide.SELL).attributes["proposedLots"] shouldBe null
        val buy = ReviewDecision(ReviewAction.BUY, accountRef, candidateRef, reason = idea.reason,
            counterArgument = idea.counterArgument, uncertainty = idea.uncertainty)
        larger.forCheck(candidate, listOf(buy)) shouldBe sized
        larger.forCheck(candidate, listOf(buy, buy)).attributes["proposedLots"] shouldBe null
        larger.forCheck(candidate, listOf(buy.copy(accountRef = "A2"))).attributes["proposedLots"] shouldBe null
        larger.copy(accountRefsById = mapOf(1L to accountRef, 2L to accountRef))
            .forCheck(candidate, TradeSide.BUY).attributes["proposedLots"] shouldBe null
        val draft = larger.recommendations.single()
        fun withDraft(proposal: ru.enzolu.invest.domain.digest.RecommendationDraft) =
            larger.copy(recommendations = listOf(proposal)).forCheck(candidate, TradeSide.BUY)
        val informational = draft.copy(trade = null, blocks = setOf("REVIEW_ACTION"))
        val preview = withDraft(informational)
        preview.attributes["proposedLots"] shouldBe null
        preview.attributes["exampleLots"] shouldBe "1"
        for (kind in listOf(ru.enzolu.invest.domain.digest.ReviewKind.UNCHANGED,
            ru.enzolu.invest.domain.digest.ReviewKind.CANCELLED)) {
            val review = ru.enzolu.invest.domain.digest.TradeReview(7L, candidateUid, kind, "prior", listOf(pe.id))
            val unavailable = larger.copy(recommendations = listOf(informational), tradeReviews = listOf(review))
                .forCheck(candidate, TradeSide.BUY).attributes
            unavailable["proposedLots"] shouldBe null
            unavailable["exampleLots"] shouldBe null
        }
        withDraft(draft.copy(trade = terms.copy(accountId = 2L))).attributes["proposedLots"] shouldBe null
        withDraft(draft.copy(trade = null, blocks = setOf("POLICY"))).attributes["proposedLots"] shouldBe null
        withDraft(draft.copy(trade = terms.copy(levels =
            ru.enzolu.invest.domain.digest.PriceLevels(BigDecimal("48"), BigDecimal("52")))))
            .attributes["checkPrice"] shouldBe "52"
    }

    @Test
    fun `verified outside bond uses issue yield for valuation and RGBITR for benchmark`() {
        val base = analytical(snapshot(1, total = money("105000"), cash = money("105000"), positions = emptyList()))
        val ref = "CAND_1"
        val uid = InstrumentUid("screened-bond")
        val bond = instrument(uid, "BOND").copy(type = InstrumentType.BOND, classCode = "TQOB",
            nominal = money("1000"), sector = "government", bondTickPoints = BigDecimal("0.01"))
        val profile = ProfileBuilder.build(bond, ru.enzolu.invest.domain.market.SecurityInfo(
            "BOND", "1228", null, null, false, false, now, "ofz_bond", qualifiedOnly = false),
            null, null, now).copy(averageTradedValue20 = BigDecimal("100000000"))
        fun fact(id: String, metric: FactMetric, value: FactValue.Decimal) = ru.enzolu.invest.domain.digest.Fact(
            id, metric, value, FactSource.MOEX_ISS, today, accountRef = "A1", instrumentRef = ref)
        val yield = fact("F900001", FactMetric.BOND_YIELD, FactValue.Decimal(BigDecimal("15"), FactUnit.PERCENT))
        val curve = fact("F900002", FactMetric.CURVE_YIELD, FactValue.Decimal(BigDecimal("12"), FactUnit.PERCENT))
            .copy(dimension = "730")
        val close = fact("F900003", FactMetric.CLOSE_TO, FactValue.Decimal(BigDecimal("1015"), FactUnit.RUB_PER_UNIT, rub))
        val index = ru.enzolu.invest.domain.digest.Fact("F900004", FactMetric.INDEX_CLOSE,
            FactValue.Decimal(BigDecimal("600"), FactUnit.POINTS), FactSource.MOEX_ISS, today, dimension = "RGBITR")
        val facts = listOf(yield, curve, close)
        val proof = ru.enzolu.invest.domain.digest.BondQuoteBasis(uid, bond.ticker, bond.classCode, today,
            BigDecimal("100"), BigDecimal("1000"), BigDecimal("15"), bond.bondTickPoints)
        val context = CandidateBuyContext(
            CandidateBuyBinding(uid, 1, "A1", bond.ticker, setOf("F900001", "F900002", "F900003"), ref),
            CandidatePromotionEvidence(true, true, true, true, true, false), bond, profile, BigDecimal("1015"), null,
            facts.associate { it.id to TradeEvidence(today, valuation = it.id != "F900003") }, facts, bondQuote = proof)
        val request = ru.enzolu.invest.domain.digest.DecisionRequest(facts + index, mapOf(ref to bond.ticker),
            ru.enzolu.invest.domain.digest.PolicyContext(loadedPolicy.status, loadedPolicy.strategic.allocation,
                loadedPolicy.strategic.maxDrawdownAlert), candidateInstrumentRefs = setOf(ref))
        val reason = EvidenceStatement("Доходность выпуска [F900001] выше кривой [F900002]", listOf("F900001", "F900002"))
        val idea = TradeIdea("A1", ref, ru.enzolu.invest.domain.policy.TradeSide.BUY, 2, BigDecimal("2050"),
            ru.enzolu.invest.domain.policy.Confidence.HIGH, today.plusDays(2), 90, reason, reason, reason,
            EvidenceStatement("Цена может снизиться [F900003]", listOf("F900003")), reason.copy(text = "Есть риск"))
        val monday = today.plusDays(6)
        val morning = now.plusSeconds(6 * 86400 - 3600)
        val friday = monday.minusDays(3)
        val fridayContext = context.copy(facts = facts.map { it.copy(date = friday) }, bondQuote = null,
            tradeEvidence = context.tradeEvidence.mapValues { it.value.copy(date = friday) })
        fun projected(row: CandidateBuyContext) = base.copy(policy = loadedPolicy,
            sheet = base.sheet.copy(date = monday, capturedAt = morning, commentaryAllowed = true,
                accounts = base.sheet.accounts.map { it.copy(snapshotDate = monday) }))
            .withCandidateBuyContexts(mapOf(ref to row))
        projected(fridayContext).modelRequest()!!.candidateInstrumentRefs shouldBe setOf(ref)
        ru.enzolu.invest.digest.review.ReviewCandidateBuilder().build(
            ru.enzolu.invest.domain.review.ReviewRequest(morning), projected(fridayContext)).single().coverage shouldBe
            ru.enzolu.invest.domain.review.ReviewCoverage.VERIFIED
        val wrongDay = fridayContext.copy(facts = fridayContext.facts.map {
            if (it.metric == FactMetric.CURVE_YIELD) it.copy(date = monday) else it
        })
        projected(wrongDay).modelRequest()!!.candidateInstrumentRefs shouldBe emptySet()
        val original = base.copy(sheet = base.sheet.copy(facts = base.sheet.facts + index))
        fun assess(row: CandidateBuyContext) = original.copy(candidateBuyContexts = mapOf(ref to row))
            .assessTrades(request, Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
            .recommendations.single()
        val accepted = assess(context)
        accepted.blocks shouldBe emptySet()
        val replaced = context.copy(facts = listOf(yield,
            curve.copy(value = FactValue.Decimal(BigDecimal("5"), FactUnit.PERCENT)), close))
        assess(replaced).trade shouldBe null
        assess(context.copy(tradeEvidence = context.tradeEvidence - curve.id)).trade shouldBe null
        val terms = requireNotNull(accepted.trade)
        terms.referenceRub.compareTo(BigDecimal("1015")) shouldBe 0
        terms.bondQuote shouldBe proof
        val input = original.withCandidateBuyContexts(mapOf(ref to context))
        val issued = input.assessTrades(request, Commentary.Valid(
            DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        issued.sheet.facts shouldBe original.sheet.facts + facts
        issued.instrumentUids[ref] shouldBe uid
        issued.recommendations.single().evidence.all { id -> issued.sheet.facts.count { it.id == id } == 1 } shouldBe true
        val row = ru.enzolu.invest.digest.review.ReviewCandidateBuilder().build(
            ru.enzolu.invest.domain.review.ReviewRequest(now), input,
        ).single().copy(attributes = mapOf("proposedLots" to "1", "checkPrice" to "1015"))
        fun preview(quote: ru.enzolu.invest.domain.digest.BondQuoteBasis?) =
            input.copy(recommendations = listOf(accepted.copy(trade = terms.copy(bondQuote = quote))))
                .forCheck(row, TradeSide.BUY).attributes
        preview(proof)["checkPrice"] shouldBe "100"
        preview(null)["proposedLots"] shouldBe null
        preview(proof.copy(date = today.minusDays(1)))["proposedLots"] shouldBe null
        preview(proof.copy(board = "TQCB"))["proposedLots"] shouldBe null
        preview(proof.copy(nominalRub = BigDecimal("500"), cleanPoints = BigDecimal("200")))["proposedLots"] shouldBe null
        terms.benchmark shouldBe "RGBITR"
        terms.benchmarkValue.compareTo(BigDecimal("600")) shouldBe 0
        assess(context.copy(benchmark = curve)).trade shouldBe null
        assess(context.copy(bondQuote = proof.copy(board = "TQCB"))).trade?.bondQuote shouldBe null
    }

    @Test
    fun `fund candidate close can satisfy local valuation admission`() {
        val base = analytical(snapshot(1, total = money("1050"), cash = money("1050"), positions = emptyList()))
        val accountRef = base.analyses.keys.single()
        val candidateUid = InstrumentUid("uid-fund-candidate")
        val candidateRef = "I-FUND-CANDIDATE"
        val candidateInstrument = Instrument(candidateUid, "FIGI-FUND-CANDIDATE", "FUND", "TQBR", "RU000FUNDCAND",
            InstrumentType.ETF, "Fund", null, 1, rub, null, emptySet(), "EMITTER-FUND", now,
            fundFocus = "equity")
        val candidateProfile = ProfileBuilder.build(candidateInstrument,
            ru.enzolu.invest.domain.market.SecurityInfo("FUND", "EMITTER-FUND", null, null, false, false, now,
                "exchange_ppif", qualifiedOnly = false), null, null, now).copy(averageTradedValue20 = BigDecimal("100000000"))
        val benchmark = ru.enzolu.invest.domain.digest.Fact("F900002", FactMetric.INDEX_CLOSE,
            FactValue.Decimal(BigDecimal("4000"), FactUnit.POINTS), FactSource.MOEX_ISS, today, dimension = "MCFTR")
        val close = ru.enzolu.invest.domain.digest.Fact("F900001", FactMetric.CLOSE_TO,
            FactValue.Decimal(BigDecimal("50"), FactUnit.RUB_PER_UNIT, rub), FactSource.MOEX_ISS, today,
            accountRef = accountRef, instrumentRef = candidateRef)
        val request = ru.enzolu.invest.domain.digest.DecisionRequest(
            listOf(close, benchmark), mapOf(candidateRef to "FUND"),
            ru.enzolu.invest.domain.digest.PolicyContext(loadedPolicy.status, loadedPolicy.strategic.allocation,
                loadedPolicy.strategic.maxDrawdownAlert),
            candidateInstrumentRefs = setOf(candidateRef),
        )
        fun statement(text: String) = EvidenceStatement("$text [F900001]", listOf("F900001"))
        val idea = TradeIdea(accountRef, candidateRef, ru.enzolu.invest.domain.policy.TradeSide.BUY, 1,
            BigDecimal("300"), ru.enzolu.invest.domain.policy.Confidence.HIGH, today.plusDays(30), 180,
            statement("Фонд соответствует цели"), statement("Цена подтверждена"), statement("Ликвидность подтверждена"),
            statement("Цена может снизиться"), statement("Данные ограничены"))
        val context = CandidateBuyContext(
            CandidateBuyBinding(candidateUid, 1, accountRef, "FUND", setOf("F900001"), candidateRef),
            CandidatePromotionEvidence(true, true, true, true, true, false), candidateInstrument, candidateProfile,
            BigDecimal("50"), benchmark, mapOf("F900001" to TradeEvidence(today, valuation = true)), listOf(close),
        )

        val result = base.copy(
            instrumentUids = base.instrumentUids + (candidateRef to candidateUid),
            candidateBuyContexts = mapOf(candidateRef to context),
        ).assessTrades(request, Commentary.Valid(DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))

        result.recommendations.single().blocks shouldBe emptySet()
        result.recommendations.single().action shouldBe ru.enzolu.invest.domain.digest.Advice.BUY
        val rounded = base.copy(candidateBuyContexts = mapOf(candidateRef to context.copy(priceRub = BigDecimal("50.00"))))
        rounded.assessTrades(request, Commentary.Valid(
            DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea)),
        )).recommendations.single().blocks shouldBe emptySet()
        val curve = benchmark.copy(metric = FactMetric.CURVE_YIELD, dimension = "1",
            value = FactValue.Decimal(BigDecimal("15"), FactUnit.PERCENT))
        val bad = base.copy(candidateBuyContexts = mapOf(candidateRef to context.copy(benchmark = curve)))
            .assessTrades(request.copy(facts = listOf(close, curve)), Commentary.Valid(
                DecisionSet(false, emptyList(), emptyList(), emptyList(), listOf(idea))))
        bad.recommendations.single().trade shouldBe null
    }
}
