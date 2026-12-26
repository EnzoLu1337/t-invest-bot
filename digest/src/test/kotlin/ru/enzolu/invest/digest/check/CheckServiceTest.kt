package ru.enzolu.invest.digest.check

import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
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
    fun `compact report distinguishes next lot from original factor breach and details show margins`() {
        val limits = policy().limits.copy(
            positionShare = LimitLevels(Ratio.ofPercent("91"), Ratio.ofPercent("92")),
            factorShare = mapOf(FactorTag.BANKS to LimitLevels(Ratio.ofPercent("91.4"), Ratio.ofPercent("95"))),
        )
        val source = PolicySource { PolicyLoad.Loaded(policy().copy(limits = limits)) }
        val corrections = mapOf("SBER" to InstrumentOverride("SBER", null, setOf(FactorTag.BANKS), null, null))
        val done = service(source = source, corrections = corrections).check(buy.copy(lots = 8, price = BigDecimal("300")))
            .shouldBeInstanceOf<CheckResult.Done>()
        val renderer = CheckRenderer()
        val compact = renderer.summary(done)
        compact shouldContain "Максимум по политике: 3 лота"
        compact.lines().single { it.startsWith("Почему не") } shouldBe "Почему не 4 лота: доля позиции SBER."
        compact shouldContain "Фактор «Финансовый сектор»"
        compact shouldNotContain "шт.."
        compact shouldNotContain "Облигации:"
        val details = renderer.render(done)
        details shouldContain "92,40 %"
        details shouldContain "90,90 %"
        details shouldContain "запас 0,10 п. п."
        details shouldContain "жёсткий 92,00 %"
        details shouldContain "91,40 %"
        details shouldContain "Финансовый сектор»: SBER"
        details shouldContain "Фактор «Финансовый сектор»: 90,00 % → 90,90 %"
        details shouldContain "Следующий объём: 4 лота"
        (compact.length < details.length) shouldBe true
        compact shouldNotContain "жёсткий 100,00 %"
        details shouldNotContain "uid:"
    }

    @Test
    fun `insufficient cash reserve is a minimum not an exceeded maximum`() {
        val policy = policy().let { it.copy(limits = it.limits.copy(minCashShareAfterPlan = Ratio.ofPercent("9"))) }
        val done = service(source = PolicySource { PolicyLoad.Loaded(policy) })
            .check(buy.copy(lots = 5, price = BigDecimal("300"))).shouldBeInstanceOf<CheckResult.Done>()
        val text = CheckRenderer().summary(done)
        text shouldContain "Остаток ниже минимума: 8,50 %"
        text shouldContain "минимум 9,00 %"
        text shouldNotContain "Превышен жёсткий лимит: остаток денег"
    }

    @Test
    fun `cash shortage includes commission on requested lots without booking an expense`() {
        val policy = policy().let { it.copy(limits = it.limits.copy(commissionRate = Ratio.ofPercent("0.1"))) }
        val result = service(source = PolicySource { PolicyLoad.Loaded(policy) })
            .check(buy.copy(lots = 2, price = BigDecimal("11000")))
        val html = CheckRenderer().render(result).replace(' ', ' ')
        html shouldContain "Нужно с комиссией: 22 022,00 ₽"
        html shouldContain "Доступно: 10 000,00 ₽"
        html shouldContain "Не хватает: 12 022,00 ₽"
        html shouldNotContain "К списанию"
        html shouldNotContain "Заявка выставлена"
    }

    @Test
    fun `maximum preview replaces request on same snapshot and changed account is rejected`() {
        val done = service().check(buy.copy(price = BigDecimal("300"))).shouldBeInstanceOf<CheckResult.Done>()
        val maximum = done.maximum()!!
        val text = CheckRenderer().summary(maximum).replace(' ', ' ')
        text shouldContain "Запрошено: 33 лота"
        text shouldContain "К списанию: 9 900,00 ₽"
        text shouldContain "В позиции: 300 → 333 шт."
        text shouldNotContain "меньший объём"
        service().check(buy.copy(expectedAccount = "another")).shouldBeInstanceOf<CheckResult.Rejected>().reason shouldContain "счёт"
    }

    @Test
    fun `sell subtracts the fee from proceeds and keeps the unsold position at snapshot price`() {
        val policy = policy().let { it.copy(limits = it.limits.copy(commissionRate = Ratio.ofPercent("0.1"))) }
        val result = service(source = PolicySource { PolicyLoad.Loaded(policy) })
            .check(buy.copy(side = TradeSide.SELL, lots = 10, price = BigDecimal("310")))
        val text = CheckRenderer().render(result).replace(' ', ' ')
        text shouldContain "Комиссия по политике: 3,10 ₽"
        text shouldContain "К получению: 3 096,90 ₽"
        text shouldContain "Всего: 100 000,00 ₽ → 100 096,90 ₽"
        text shouldContain "В позиции: 300 → 290 шт."
        text shouldContain "Цена продажи относительно оценки: +100,00 ₽"
        text shouldContain "Изменение счёта: +96,90 ₽"
    }

    @Test
    fun `tranche reduction and missing liquidity give different explanations`() {
        val limits = policy().limits
        fun render(changed: Limits): String {
            val source = PolicySource { PolicyLoad.Loaded(policy().copy(limits = changed)) }
            return CheckRenderer().render(service(source = source).check(buy.copy(lots = 5, price = BigDecimal("300"))))
        }
        val reduced = render(limits.copy(trancheShareOfCash = LimitLevels(Ratio.ofPercent("10"), Ratio.ofPercent("20"))))
        reduced shouldContain "Допустимо: 3 лота"
        reduced shouldContain "К списанию: 900,00 ₽"
        reduced shouldContain "9,00 % · лимит 10,00 %"
        reduced shouldContain "мягкий лимит: доля покупки"
        val blocked = render(limits.copy(liquidity = LiquidityLimits(BigDecimal.ONE, BigDecimal.ZERO)))
        blocked shouldContain "нет данных об обороте"
        blocked shouldNotContain "К списанию"
        blocked shouldNotContain "Допустимо:"
    }

    @Test
    fun `stale suggested lot or changed identity cannot silently change quantity`() {
        val service = service()
        val hint = CheckSuggestion(SBER, "SBER", InstrumentType.SHARE, 1, CurrencyCode.RUB)
        service.check(buy.copy(expectedAccounts = setOf(-1L))).shouldBeInstanceOf<CheckResult.Rejected>()
            .reason shouldContain "Список счетов изменился"
        for (old in listOf(hint.copy(lot = 10), hint.copy(uid = InstrumentUid("other")), hint.copy(type = InstrumentType.ETF))) {
            service.check(buy.copy(expected = old)).shouldBeInstanceOf<CheckResult.Rejected>().reason shouldContain "изменились"
        }
    }

    @Test
    fun `issuer exposure includes another issue and excludes funds from the same group`() {
        val a = sberInstrument(now).copy(emitterId = "123")
        val b = a.copy(uid = InstrumentUid("uid-b"), ticker = "OTHER")
        val c = a.copy(uid = InstrumentUid("uid-c"), ticker = "FUND", type = InstrumentType.ETF)
        delegate.catalogue = listOf(a, b, c).associateBy { it.uid }
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account) = delegate.portfolio(account).let { snapshot ->
                snapshot.copy(positions = listOf(a, b, c).map {
                    snapshot.positions.single().copy(instrumentUid = it.uid, quantity = BigDecimal("100"), marketValue = rub("30000"))
                })
            }
        }
        val html = CheckRenderer().render(service(broker).check(buy.copy(price = BigDecimal("300"))))
        html shouldContain "Группа эмитента: 60,00 % → 60,30 %"
        html shouldContain "Доля позиции: 30,00 % → 30,30 %"
        html shouldContain "Состав группы: OTHER, SBER"
        html shouldNotContain "Состав группы: FUND"
    }

    @Test
    fun `check reports gross commission net cash and exposure for the actual lot size`() {
        delegate.catalogue = mapOf(SBER to sberInstrument(now).copy(lot = 10, emitterId = "123"))
        val policy = policy().let { it.copy(limits = it.limits.copy(commissionRate = Ratio.ofPercent("0.1"))) }
        val service = service(source = PolicySource { PolicyLoad.Loaded(policy) })
        val html = CheckRenderer().render(service.check(buy.copy(lots = 2, price = BigDecimal("300")))).replace(' ', ' ')
        html shouldContain "Счёт: Брокерский счёт"
        html shouldContain "1 лот = 10 шт."
        html shouldContain "2 лота · 20 шт."
        html shouldContain "Стоимость бумаг: 6 000,00 ₽"
        html shouldContain "Комиссия по политике: 6,00 ₽"
        html shouldContain "К списанию: 6 006,00 ₽"
        html shouldContain "В позиции: 300 → 320 шт."
        html shouldContain "Акции: 90,00 % → 96,01 %"
        html shouldContain "Группа эмитента: 90,00 % → 96,01 %"
        html shouldContain "Деньги: 10 000,00 ₽ → 3 994,00 ₽"
        html shouldContain "Заявка не выставлялась"
        html shouldNotContain "принято"
        html shouldNotContain "ликвидность проверена"
    }

    @Test
    fun `reduced buy and sale distinguish requested and allowed cash flows`() {
        val service = service()
        val buyText = CheckRenderer().render(service.check(buy.copy(lots = 40, price = BigDecimal("300")))).replace(' ', ' ')
        buyText shouldContain "Запрошено: 40 лотов · 40 шт."
        buyText shouldContain "Допустимо: 33 лота · 33 шт."
        buyText shouldContain "К списанию: 9 900,00 ₽"
        buyText shouldContain "не хватает денег"
        buyText shouldContain "Группа эмитента: неизвестна"
        val sellText = CheckRenderer().render(service.check(buy.copy(side = TradeSide.SELL, lots = 400, price = BigDecimal("310")))).replace(' ', ' ')
        sellText shouldContain "Допустимо: 300 лотов · 300 шт."
        sellText shouldContain "К получению: 93 000,00 ₽"
        sellText shouldContain "В позиции: 300 → 0 шт."
        sellText shouldContain "лимиты покупки не применяются"
    }

    @Test
    fun `missing cash is not a verified balance`() {
        val broker = object : BrokerPort by delegate {
            override fun portfolio(account: Account) = delegate.portfolio(account).copy(cashObserved = false)
        }
        service(broker).check(buy.copy(price = BigDecimal.ONE)) shouldBe CheckResult.Rejected("Неизвестен остаток денег на счёте")
    }

    @Test
    fun `suggestions use stored positions only and skip ambiguous tickers`() {
        val instruments = listOf("Z", "DUP", "DUP", "BAD/", "A", "B", "C", "D", "E", "F", "TEST@").mapIndexed { i, ticker ->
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
        service.suggestions().map { it.ticker } shouldBe emptyList()
        reads shouldBe 0
        service.check(buy.copy(ticker = "A", price = BigDecimal.ONE))
        service.suggestions().map { it.ticker } shouldBe listOf("A", "B", "C", "D", "E", "F", "TEST@", "Z")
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
            override fun lastSuccessfulAt(isins: Set<String>, asOf: Instant) = error("unexpected status read")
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
            override fun lastSuccessfulAt(isins: Set<String>, asOf: Instant) = error("unexpected status read")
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

        val check = service(broker)
        for (prior in listOf(bond.copy(nominal = rub("500")), bond.copy(classCode = "TQCB"))) {
            check.check(sellBond.copy(expected = CheckSuggestion.from(prior)))
                .shouldBeInstanceOf<CheckResult.Rejected>().reason shouldContain "изменились"
        }
        val done = check.check(sellBond.copy(expected = CheckSuggestion.from(bond))).shouldBeInstanceOf<CheckResult.Done>()

        val html = CheckRenderer().render(done)
        html.replace(' ', ' ') shouldContain "Номинал за бумагу: 1 000,00 ₽"
        html shouldContain "Чистая стоимость: 980,00 ₽"
        html shouldContain "НКД: 10,00 ₽"
        html shouldContain "Сумма с НКД: 990,00 ₽"
        html shouldContain "К получению: 990,00 ₽"
        html shouldContain "В позиции: 2 → 1 шт."
        html shouldNotContain "Ликвидность:"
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
        val market = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock, operations)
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
