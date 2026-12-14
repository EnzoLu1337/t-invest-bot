package ru.enzolu.invest.digest.check

import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.policy.HardRule
import ru.enzolu.invest.analytics.policy.HardRuleBlock
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.RatingCheck
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.policy.TradeStatus
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.*
import ru.enzolu.invest.digest.policy.*
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.*
import ru.enzolu.invest.domain.port.*
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class CheckServiceTest {
    private val now = Instant.parse("2026-11-06T16:05:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val delegate = FakeBroker(now).apply {
        accounts = listOf(BrokerAccount("main", "Брокерский счёт", null, BrokerAccountType.BROKERAGE))
    }
    private val moex = FakeMoex()
    private val cbr = FakeCbr()
    private val store = inMemoryMarketStore()
    private val bond = sberInstrument(now).copy(
        uid = InstrumentUid("bond-uid"), ticker = "SU26246RMFS7", classCode = "TQOB",
        type = InstrumentType.BOND, sector = "government", nominal = rub("1000"),
    )
    private val buy = CheckRequest(TradeSide.BUY, "SBER", 1, null)
    private val sellBond = CheckRequest(TradeSide.SELL, bond.ticker, 1, BigDecimal("98"))

    @Test
    fun `suggestions use stored positions only and skip ambiguous tickers`() {
        val instruments = listOf("Z", "DUP", "DUP", "BAD@", "A", "B", "C", "D", "E", "F").mapIndexed { i, ticker ->
            sberInstrument(now).copy(uid = InstrumentUid("test-$i"), ticker = ticker)
        }
        delegate.catalogue = instruments.associateBy { it.uid }
        var reads = 0
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account): PortfolioSnapshot = delegate.portfolio(account).let { snapshot ->
                reads++
                snapshot.copy(positions = instruments.map { snapshot.positions.single().copy(instrumentUid = it.uid) })
            }
        }
        val service = service(broker)
        service.suggestedTickers() shouldBe emptyList()
        reads shouldBe 0
        service.check(buy.copy(ticker = "A", price = BigDecimal.ONE))
        service.suggestedTickers() shouldBe listOf("A", "B", "C", "D", "E", "F")
        reads shouldBe 1
    }

    @Test
    fun `missing accrued interest and owner grade avoid candidate research`() {
        val today = LocalDate.parse("2026-11-06")
        val candidate = bond.copy(classCode = "TQCB", sector = null, ticker = "TEST", isin = "RU0000000011")
        delegate.foundInstrument = candidate
        val request = buy.copy(ticker = candidate.ticker, price = BigDecimal("98"))
        var lookups = 0
        val history = object : IssueRatingRepository {
            override fun reserveAgencyQuery(weekStart: LocalDate) = false
            override fun append(check: RatingCheck) = Unit
            override fun latest(isins: Set<String>, asOf: Instant) = emptyMap<String, RatingCheck>()
        }
        val ratings = IssueRatingSync(IssueRatingSource { _, _ -> lookups++; emptyList() }, history, clock)
        service(ratings = ratings).check(request) shouldBe CheckResult.Rejected("нет НКД")
        moex.failing = setOf(candidate.ticker)
        store.bars.saveAll(listOf(DailyBar(candidate.ticker, "TQCB", today, BigDecimal.ONE, MoexMarket.BONDS.unit,
            null, accruedInterest = BigDecimal.ONE)))
        val rating = ru.enzolu.invest.domain.instrument.RatingInfo(CreditRating.parse("AAA")!!, "Тест", today)
        val override = InstrumentOverride(candidate.ticker, null, null, rating, null)
        service(ratings = ratings, corrections = mapOf(candidate.ticker to override)).check(request).shouldBeInstanceOf<CheckResult.Done>()
        lookups shouldBe 0
        service(ratings = ratings).check(request).shouldBeInstanceOf<CheckResult.Done>()
        lookups shouldBe 1
    }

    @Test
    fun `unheld candidate uses exact fresh issue proof and still blocks below policy minimum`() {
        val today = LocalDate.parse("2026-11-06")
        val candidate = bond.copy(classCode = "TQCB", sector = null, ticker = "TEST", isin = "RU0000000011")
        delegate.foundInstrument = candidate
        val row = IssueRating("НКР", "A+.ru", today, "TBND", "NW",
            "https://ratings.ru/ratings/press-releases/Example-RA-061126/", now)
        var check = RatingCheck(candidate.isin!!, now, listOf(row))
        val history = object : IssueRatingRepository {
            override fun reserveAgencyQuery(weekStart: LocalDate) = error("read only")
            override fun append(check: RatingCheck) = error("read only")
            override fun latest(isins: Set<String>, asOf: Instant) = mapOf(check.isin to check).filterKeys { it in isins }
        }
        val service = service(history = history)
        fun reason(): HardRule {
            moex.failing = setOf(candidate.ticker)
            store.bars.saveAll(listOf(DailyBar(candidate.ticker, "TQCB", today, BigDecimal.ONE, MoexMarket.BONDS.unit,
                null, accruedInterest = BigDecimal.ONE)))
            val done = service.check(buy.copy(ticker = candidate.ticker, price = BigDecimal("98"))).shouldBeInstanceOf<CheckResult.Done>()
            return done.result.outcomes.single().notes.filterIsInstance<HardRuleBlock>().single().reason
        }
        reason() shouldBe HardRule.RATING_BELOW_MINIMUM
        check = check.copy(rows = listOf(row.copy(confirmedAt = null)))
        reason() shouldBe HardRule.RATING_UNKNOWN
    }

    @Test
    fun `missing policy rejects before any broker or market call`() {
        var brokerCalls = 0
        val broker = object : BrokerPort by delegate {
            override fun accounts(): List<BrokerAccount> {
                brokerCalls++
                error("must not call broker")
            }
        }
        val service = service(broker, PolicySource { PolicyLoad.Missing("test-policy.yaml") })

        service.check(buy) shouldBe CheckResult.Rejected("Политика не загружена: test-policy.yaml")
        brokerCalls shouldBe 0
        moex.historyCalls.size shouldBe 0
        moex.infoCalls.size shouldBe 0
        cbr.fxCalls.size shouldBe 0
    }

    @Test
    fun `selects the largest nonempty brokerage or IIS account and uses the live quote`() {
        delegate.accounts = listOf(
            BrokerAccount("other", "Другой", null, BrokerAccountType.OTHER),
            BrokerAccount("dfa", "ЦФА", null, BrokerAccountType.DFA),
            BrokerAccount("main", "Брокерский счёт", null, BrokerAccountType.BROKERAGE),
            BrokerAccount("iis", "ИИС", null, BrokerAccountType.IIS),
        )
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account): PortfolioSnapshot = delegate.portfolio(account).let {
                val cash = when (account.brokerAccountId) {
                    "main" -> "10000"
                    "iis" -> "20000"
                    else -> "50000"
                }
                it.copy(cash = rub(cash), totalValue = rub("90000") + rub(cash))
            }
        }
        delegate.quotedPrice = LastPrice(SBER, BigDecimal("300"), now)

        val done = service(broker).check(buy).shouldBeInstanceOf<CheckResult.Done>()

        done.account.brokerAccountId shouldBe "iis"
        done.instrument.uid shouldBe SBER
        done.priceTime shouldBe now
        done.result.outcomes.single().status shouldBe TradeStatus.ACCEPTED
        moex.historyCalls.size shouldBe 0
    }

    @Test
    fun `held bond divides position accrued interest by quantity and uses manual price`() {
        delegate.catalogue = mapOf(bond.uid to bond)
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account): PortfolioSnapshot = delegate.portfolio(account).let {
                val position = it.positions.single().copy(instrumentUid = bond.uid, quantity = BigDecimal("2"),
                    marketValue = rub("1960"), accruedInterest = rub("20"))
                it.copy(positions = listOf(position), totalValue = rub("11980"))
            }
            override fun lastPrice(uid: InstrumentUid): LastPrice? = error("manual price must bypass quote")
        }

        val done = service(broker).check(sellBond).shouldBeInstanceOf<CheckResult.Done>()

        done.priceTime shouldBe null
        done.result.outcomes.single().trade.unitPriceRub shouldBeEqualComparingTo BigDecimal("990")
    }

    @Test
    fun `nonheld bond without accrued interest in its latest bar rejects`() {
        delegate.foundInstrument = bond

        service().check(sellBond) shouldBe CheckResult.Rejected("нет НКД")
        moex.historyCalls.single().secid shouldBe bond.ticker
    }

    @Test
    fun `nonrub price without FX rejects`() {
        delegate.foundInstrument = sberInstrument(now).copy(
            uid = InstrumentUid("usd-uid"), ticker = "USDSTOCK", currency = CurrencyCode.USD,
        )

        service().check(buy.copy(ticker = "USDSTOCK", price = BigDecimal.ONE)) shouldBe
            CheckResult.Rejected("Нет курса ЦБ для USD")
    }

    @Test
    fun `broker error is returned without leaking other failures`() {
        val broker = object : BrokerPort by delegate {
            override fun accounts(): List<BrokerAccount> = throw BrokerException("T-Invest UNAVAILABLE")
        }
        service(broker).check(buy) shouldBe CheckResult.Rejected("T-Invest UNAVAILABLE")

        val badSource = PolicySource { error("SQL details") }
        service(source = badSource).check(buy) shouldBe
            CheckResult.Rejected("внутренняя ошибка, подробности в логах.")
    }

    private fun service(broker: BrokerPort = delegate, source: PolicySource = PolicySource { PolicyLoad.Loaded(policy()) },
        history: IssueRatingRepository? = null, ratings: IssueRatingSync? = null,
        corrections: Map<String, InstrumentOverride> = emptyMap()): CheckService {
        val accounts = InMemoryAccounts()
        val instruments = InMemoryInstruments()
        val snapshots = InMemorySnapshots()
        val operations = InMemoryOperations()
        val sync = PortfolioSync(broker, accounts, instruments, snapshots, operations, clock)
        val market = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock)
        val overrides = OverridesSource { OverridesLoad.Loaded(corrections) }
        val analysis = PortfolioAnalysis(store, operations, snapshots, instruments, clock, source, overrides, history)
        return CheckService(broker, sync, market, analysis, source, overrides, store, clock, ratings)
    }

    private fun policy(): InvestmentPolicy {
        val one = Ratio(BigDecimal.ONE)
        val cap = LimitLevels(one, one)
        return InvestmentPolicy(
            PolicyStatus.APPROVED,
            Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
                AssetClass.entries.associateWith { Band(Ratio.ofPercent("25"), one) }, Ratio.ofPercent("15"),
                Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
            Limits(cap, cap, cap, emptyMap(), cap, Ratio.ZERO, LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
                CreditLimits(CreditRating.parse("AAA")!!, emptySet(), one, one), Ratio.ZERO),
            Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM),
                StagedBuying(3, 5), Ratio.ofPercent("5"), PreCatalystBuy(true, Confidence.HIGH),
                AveragingDown(true, Ratio.ofPercent("10"), 30, 2), setOf(ThesisReviewEvent.REPORT)),
            Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true, setOf(CurrencyCode.RUB), 5, 2, 60, emptySet()),
            emptyList(),
        )
    }
}
