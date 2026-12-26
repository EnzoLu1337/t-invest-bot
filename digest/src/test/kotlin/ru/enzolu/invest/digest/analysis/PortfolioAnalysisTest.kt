package ru.enzolu.invest.digest.analysis

import ru.enzolu.invest.domain.policy.*
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.WatchCommand
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.math.MathContext
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.bond.BondMath
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.portfolio.BondEvent
import ru.enzolu.invest.analytics.portfolio.EventKind
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.InMemoryInstruments
import ru.enzolu.invest.digest.collect.InMemoryOperations
import ru.enzolu.invest.digest.collect.InMemorySnapshots
import ru.enzolu.invest.digest.collect.SBER
import ru.enzolu.invest.digest.collect.inMemoryMarketStore
import ru.enzolu.invest.digest.collect.rub
import ru.enzolu.invest.digest.collect.sberInstrument
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioAnalysisTest {

    @Test
    fun `unpriced foreign deposits suppress annual return without discarding independent TWR`() {
        operations.saveAll(listOf(
            operation("rub", "2025-10-30T09:00:00Z", OperationType.INPUT, "1000"),
            operation("usd", "2025-10-30T09:00:00Z", OperationType.INPUT, "10").copy(amount = usd("10")),
        ))
        snapshots.save(balance(1, "2000"))
        val result = analysis.analyze(sync.copy(snapshot = balance(0, "2000"))).returns
        result.xirr shouldBe null
        result.twr?.totalReturn shouldBe Ratio.ofPercent("0")
    }

    @Test
    fun `a foreign withdrawal cannot be silently discarded`() {
        val foreign = operation("withdraw", now.toString(), OperationType.OUTPUT, "-10").copy(amount = usd("-10"))
        operations.saveAll(listOf(operation("rub", "2025-10-30T09:00:00Z", OperationType.INPUT, "1000"), foreign))
        analysis.analyze(sync.copy(snapshot = balance(0, "2000"))).returns.xirr shouldBe null
    }

    @Test
    fun `canceled zero and post snapshot foreign flows leave a valid XIRR intact`() {
        val foreign = operation("withdraw", now.toString(), OperationType.OUTPUT, "-10").copy(amount = usd("-10"))
        operations.saveAll(listOf(
            operation("rub", "2025-10-30T09:00:00Z", OperationType.INPUT, "1000"),
            foreign.copy(ts = now.plusNanos(1)),
            foreign.copy(brokerOpId = "zero", amount = usd("0")),
            foreign.copy(brokerOpId = "canceled", state = OperationState.CANCELED),
        ))
        val result = analysis.analyze(sync.copy(snapshot = balance(0, "2000"))).returns
        result.xirr shouldBe Ratio.ofPercent("100")
    }

    // Friday 2026-10-30 19:05 MSK.
    private val now = Instant.parse("2026-10-30T16:05:00Z")
    private val store = inMemoryMarketStore()
    private val operations = InMemoryOperations()
    private val snapshots = InMemorySnapshots()
    private val instruments = InMemoryInstruments()
    private fun r(text: String) = Ratio(BigDecimal(text))
    private fun testPolicy() = InvestmentPolicy(
        PolicyStatus.APPROVED,
        Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
            AssetClass.entries.associateWith { Band(r("0.25"), r("1")) }, r("0.15"),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        Limits(
            LimitLevels(r("1"), r("1")), LimitLevels(r("1"), r("1")), LimitLevels(r("1"), r("1")),
            emptyMap(), LimitLevels(r("1"), r("1")), Ratio.ZERO,
            LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
            CreditLimits(CreditRating.parse("AAA")!!, emptySet(), r("1"), r("1")), Ratio.ZERO,
        ),
        Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM), StagedBuying(3, 5),
            r("0.05"), PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, r("0.10"), 30, 2),
            setOf(ThesisReviewEvent.REPORT)),
        Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true, emptySet(), 5, 2, 60, emptySet()), emptyList(),
    )
    private val policySource = ru.enzolu.invest.digest.policy.PolicySource {
        ru.enzolu.invest.digest.policy.PolicyLoad.Loaded(testPolicy())
    }
    private val overridesSource = ru.enzolu.invest.digest.policy.OverridesSource {
        ru.enzolu.invest.digest.policy.OverridesLoad.Loaded(emptyMap())
    }

    private val analysis = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC), policySource, overridesSource)

    private fun date(text: String) = LocalDate.parse(text)

    private val ofz = InstrumentUid("ofz-uid")
    private val corp = InstrumentUid("corp-uid")
    private val trur = InstrumentUid("trur-uid")
    private val account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true, brokerType = BrokerAccountType.BROKERAGE)

    private fun instrument(uid: InstrumentUid, ticker: String, classCode: String, type: InstrumentType, flags: Set<BondFlag> = emptySet()) =
        Instrument(
            uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = ticker,
            sector = if (type == InstrumentType.BOND) "government" else null, lot = 1, currency = CurrencyCode.RUB,
            nominal = if (type == InstrumentType.BOND) rub("1000") else null, flags = flags, emitterId = null, updatedAt = now,
        )

    private val known = mapOf(
        SBER to sberInstrument(now),
        ofz to instrument(ofz, "SU26233RMFS5", "TQOB", InstrumentType.BOND),
        corp to instrument(corp, "RU000A10F397", "TQCB", InstrumentType.BOND, setOf(BondFlag.FLOATING, BondFlag.AMORTIZING)),
        trur to instrument(trur, "TRUR@", "SPBRU", InstrumentType.ETF),
    )

    private val snapshot = PortfolioSnapshot(
        accountId = 1, tradingDate = date("2026-10-30"), takenAt = now, operationsSynced = true,
        totalValue = rub("48307.16"), cash = rub("42650.47"),
        positions = listOf(
            Position(SBER, BigDecimal("10"), rub("2964"), rub("296.4"), rub("280"), null, rub("164")),
            Position(ofz, BigDecimal("1"), rub("567.15"), rub("567.15"), rub("600"), rub("15.54"), rub("-32.85")),
            Position(corp, BigDecimal("2"), rub("2000"), rub("1000"), rub("1000"), rub("10"), rub("0")),
            Position(trur, BigDecimal("10"), rub("100"), rub("10"), rub("10"), null, rub("0")),
        ),
    )

    private val sync = AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, known), known, 0)

    private fun newsInput() = DigestRunFixture().modelEligibleInput.let {
        it.copy(sheet = it.sheet.copy(capturedAt = now), analyses = mapOf("A1" to analysis.analyze(sync)))
    }

    @Test
    fun `evening news matches held securities without events using the same two feeds only`() {
        val watch = WatchCommand(object : Watchlist {
            override fun entries() = listOf(Watched(InstrumentUid("watch"), "GAZP", "TQBR", null),
                Watched(InstrumentUid("other"), "SBER", "OTHER", null))
            override fun add(item: Watched) = error("no writes")
            override fun remove(uid: InstrumentUid) = error("no writes")
        }) { _, _ -> error("no lookup") }
        var exchange = 0
        var central = 0
        val command = ResearchCommand({ error("unexpected reload") }, watch,
            cbr = CbrEvents {
                central++
                it shouldBe now
                NewsPage(listOf(Headline(1, "SU26233RMFS5 · новый выпуск", now.minusSeconds(30)),
                    Headline(2, "Бюджет РФ", now)), false)
            }, source = object : NewsSource {
                override fun headlines(): NewsPage {
                    exchange++
                    return NewsPage(listOf(
                        Headline(1, "RU0009029540 · фондовый рынок & <банк>", now),
                        Headline(2, "GAZP · наблюдение", now),
                        Headline(3, "SBER · неоднозначный код", now),
                        Headline(4, "TRUR@ · будущее", now.plusSeconds(1)),
                        Headline(5, "TRUR@ · устарело", Instant.parse("2026-10-27T20:59:59Z")),
                        Headline(6, "TRUR@ · состав фонда", Instant.parse("2026-10-27T21:00:00Z")),
                        Headline(7, "XSBER · другой код", now),
                    ), false)
                }
                override fun article(expected: Headline) = throw AssertionError("unexpected article")
            })
        val input = newsInput()
        val result = command.digest(input)
        val text = result.research.lines.joinToString("\n")
        text shouldContain "Новости по портфелю"
        text shouldContain "SBER · "
        text shouldContain "фондовый рынок &amp; &lt;банк&gt;"
        text.split("https://www.moex.com/n1\"").size shouldBe 2
        text shouldContain "https://www.cbr.ru/press/event/?id=1"
        text shouldContain "TRUR@ · состав фонда"
        text shouldContain "Бюджет РФ"
        for (excluded in listOf("наблюдение", "неоднозначный код", "будущее", "устарело", "другой код", "/news")) {
            text shouldNotContain excluded
        }
        exchange shouldBe 1
        central shouldBe 1
        result.reviewed shouldBe emptySet()
        result.modelRequest() shouldBe requireNotNull(input.modelRequest())
    }

    @Test
    fun `evening news distinguishes stale and failed providers from a complete scan with no matches`() {
        val input = newsInput()
        val unavailable = ResearchCommand({ error("unexpected reload") }, cbr = CbrEvents { error("private") }) {
            NewsPage(listOf(Headline(1, "SBER · старый заголовок", now.minusSeconds(3 * 86400))), false)
        }.digest(input).research.lines.joinToString("\n")
        unavailable shouldContain "Лента Мосбиржи устарела"
        unavailable shouldContain "Лента Банка России недоступна"
        unavailable shouldNotContain "старый заголовок"
        unavailable shouldNotContain "совпадений нет"
        unavailable shouldNotContain "private"
        val quiet = ResearchCommand({ error("unexpected reload") }, cbr = CbrEvents { NewsPage(emptyList(), false) }) {
            NewsPage(listOf(Headline(1, "Другая публикация", now)), false)
        }.digest(input).research.lines.joinToString("\n")
        quiet shouldContain "По кодам бумаг из портфеля совпадений нет"
        quiet shouldContain "Других заголовков по темам рынка за три дня не найдено."
        unavailable shouldNotContain "Других заголовков"
    }

    @Test
    fun `evening market headlines cover rates inflation and indices without a portfolio event`() {
        val input = newsInput()
        fun headlines(vararg titles: String) = ResearchCommand({ error("unexpected reload") },
            cbr = CbrEvents { NewsPage(emptyList(), false) }) {
            NewsPage(titles.mapIndexed { i, title -> Headline(i + 1, title, now.minusSeconds(i.toLong())) }, false)
        }.digest(input).research.lines.joinToString("\n")
        val market = headlines("Ключевая ставка ЦБ сохранена", "Обсуждение ключевой ставки", "Инфляция замедлилась",
            "Индекс Мосбиржи вырос")
        market shouldContain "Ключевая ставка ЦБ сохранена"
        market shouldContain "Инфляция замедлилась"
        market shouldNotContain "Обсуждение ключевой ставки"
        market shouldNotContain "Индекс Мосбиржи вырос"
        val prices = headlines("Индекс Мосбиржи вырос", "Курс USD/RUB")
        prices shouldContain "Индекс Мосбиржи вырос"
        prices shouldContain "Курс USD/RUB"
    }

    @Test
    fun `evening news does not repeat links from the event review or prompt for a manual refresh`() {
        val command = ResearchCommand({ error("unexpected reload") }, history = ResearchHistory { _, _ -> emptyMap() },
            cbr = CbrEvents { NewsPage(listOf(Headline(4, "SBER · сообщения ЦБ", now)), false) }
        ) { NewsPage(listOf(Headline(4, "SBER · сообщения биржи", now)), false) }
        val text = command.digest(newsInput()).research.lines.joinToString("\n")
        text.split("https://www.moex.com/n4\"").size shouldBe 2
        text.split("https://www.cbr.ru/press/event/?id=4\"").size shouldBe 2
        text shouldNotContain "По кодам бумаг из портфеля совпадений нет"
        text shouldNotContain "/news"
    }

    @Test
    fun `rotation records only the five displayed holdings and skips incomplete feeds`() {
        val extra = (1..3).map { instrument(InstrumentUid("new-$it"), "NEW$it", "TQBR", InstrumentType.SHARE) }
        val holdings = sync.copy(
            snapshot = snapshot.copy(positions = snapshot.positions + extra.map { snapshot.positions.first().copy(instrumentUid = it.uid) }),
            instruments = known + extra.associateBy { it.uid },
        )
        val fixture = DigestRunFixture().modelEligibleInput
        val input = fixture.copy(sheet = fixture.sheet.copy(capturedAt = now), analyses = mapOf(
            "A1" to analysis.analyze(sync).copy(sync = holdings)))
        var partial = false
        var failed = false
        val command = ResearchCommand({ error("unexpected reload") }, history = ResearchHistory { _, _ -> emptyMap() },
            cbr = CbrEvents { if (failed) error("offline") else NewsPage(emptyList(), partial) }
        ) { NewsPage(emptyList(), false) }
        command.digest(input).reviewed shouldBe holdings.instruments.keys.sortedBy { it.value }.take(5).toSet()
        partial = true
        command.digest(input).reviewed shouldBe emptySet()
        partial = false
        failed = true
        command.digest(input).reviewed shouldBe emptySet()
    }

    private val fetchedAt = Instant.parse("2026-10-30T10:00:00Z")

    /** OFZ 26233: 6.1 % semiannual coupons of 30.42 RUB, maturity 2035-07-18 (MOEX ISS bondization). */
    private val ofzSchedule = BondSchedule(
        "SU26233RMFS5", CurrencyCode.RUB,
        listOf(
            "2027-01-27", "2027-07-28", "2028-01-26", "2028-07-26", "2029-01-24", "2029-07-25", "2030-01-23",
            "2030-07-24", "2031-01-22", "2031-07-23", "2032-01-21", "2032-07-21", "2033-01-19", "2033-07-20",
            "2034-01-18", "2034-07-19", "2035-01-17", "2035-07-18",
        ).map { Coupon(date(it), null, null, BigDecimal("30.42"), BigDecimal("6.1")) },
        listOf(Amortization(date("2035-07-18"), BigDecimal("1000"), maturity = true)),
        emptyList(),
        fetchedAt,
    )

    private val corpSchedule = BondSchedule(
        "RU000A10F397", CurrencyCode.RUB,
        listOf(
            Coupon(date("2026-11-06"), date("2026-11-05"), date("2026-10-06"), BigDecimal("13.59"), BigDecimal("16")),
            Coupon(date("2026-12-06"), date("2026-12-04"), date("2026-11-06"), null, BigDecimal("16")),
        ),
        listOf(
            Amortization(date("2027-07-06"), BigDecimal("500"), maturity = false),
            Amortization(date("2030-06-06"), BigDecimal("500"), maturity = true),
        ),
        emptyList(),
        fetchedAt,
    )

    private fun bar(secid: String, board: String, date: String, close: String, unit: QuoteUnit = QuoteUnit.CURRENCY, yieldPercent: String? = null) =
        DailyBar(secid, board, date(date), BigDecimal(close), unit, null, yieldPercent = yieldPercent?.let(::BigDecimal))

    private fun operation(id: String, ts: String, type: OperationType, amount: String, uid: InstrumentUid? = null,
                          quantity: String? = null, state: OperationState = OperationState.EXECUTED) = Operation(
        brokerOpId = id, accountId = 1, parentBrokerOpId = null, ts = Instant.parse(ts), type = type, rawType = type.name,
        state = state, instrumentUid = uid, quantity = quantity?.let(::BigDecimal), price = null, amount = rub(amount),
    )

    @Test
    fun `news requires consecutive expected closes and uses strict daily thresholds once per uid`() {
        val dates = generateSequence(date("2026-10-30"), MarketCalendar::previousTradingDay).take(21).toList()
        fun shares(last: String, tail: String = "100") = dates.mapIndexed { index, day ->
            bar("SBER", "TQBR", day.toString(), if (index == 0) last else if (index % 2 == 0) tail else "100")
        }
        fun bonds(last: String) = listOf(
            bar("SU26233RMFS5", "TQOB", "2026-10-29", "100", QuoteUnit.PERCENT_OF_NOMINAL),
            bar("SU26233RMFS5", "TQOB", "2026-10-30", last, QuoteUnit.PERCENT_OF_NOMINAL),
        )
        fun scan() = analysis.priceMoves(listOf(sync, sync), now)
        store.bars.saveAll(shares("104").dropLast(1) + bonds("99").takeLast(1))
        scan().checked shouldBe 0
        store.bars.saveAll(shares("103") + bonds("99"))
        scan().checked shouldBe 2
        scan().moves shouldBe emptyList()
        store.bars.saveAll(shares("104") + bonds("98"))
        scan().moves.map { it.change } shouldBe listOf(r("0.04"), r("-0.02"))
        store.bars.saveAll(shares("104", "110"))
        scan().moves.map { it.uid } shouldBe listOf(ofz)
        analysis.priceMoves(listOf(sync), now.plusSeconds(3 * 86400)).checked shouldBe 0
    }

    @Test
    fun `news neutralizes a verified split and skips comparisons without split evidence`() {
        val dates = generateSequence(date("2026-10-30"), MarketCalendar::previousTradingDay).take(21).toList()
        store.bars.saveAll(dates.mapIndexed { index, day ->
            bar("SBER", "TQBR", day.toString(), if (index == 0) "50" else "100")
        })
        val split = ru.enzolu.invest.analytics.portfolio.InstrumentAction(SBER, SBER,
            Instant.parse("2026-10-29T21:00:00Z"), 2, 1, "issuer")
        fun scan(source: InstrumentActionsSource) = PortfolioAnalysis(store, operations, snapshots, instruments,
            Clock.fixed(now, ZoneOffset.UTC), policySource, overridesSource, instrumentActions = source)
            .priceMoves(listOf(sync), now)
        val adjusted = scan { ru.enzolu.invest.analytics.portfolio.InstrumentActions(listOf(split)) }
        adjusted.checked shouldBe 1
        adjusted.moves shouldBe emptyList()
        scan { null }.checked shouldBe 0
    }

    @Test
    fun `split adjusts daily change once in both reports and preserves observed prices`() {
        given()
        val split = ru.enzolu.invest.analytics.portfolio.InstrumentAction(SBER, SBER,
            Instant.parse("2026-10-29T21:00:00Z"), 2, 1, "issuer")
        var reads = 0
        val service = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC),
            policySource, overridesSource, instrumentActions = InstrumentActionsSource {
                reads++
                ru.enzolu.invest.analytics.portfolio.InstrumentActions(listOf(split))
            })
        val view = service.analyze(sync).positions.single { it.position.instrumentUid == SBER }
        val pair = view.sessionPair(date("2026-10-30"))!!
        val expected = Ratio(BigDecimal("296.4").divide(BigDecimal("147.225"), java.math.MathContext.DECIMAL128) - BigDecimal.ONE)
        view.stats!!.dayChange shouldBe expected
        pair.change shouldBe expected
        pair.start.close shouldBe BigDecimal("294.45")
        pair.end.close shouldBe BigDecimal("296.4")
        reads shouldBe 1
    }

    @Test
    fun `unreadable split evidence suppresses price comparisons but not last close`() {
        given()
        val service = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC),
            policySource, overridesSource, instrumentActions = InstrumentActionsSource { null })
        val view = service.analyze(sync).positions.single { it.position.instrumentUid == SBER }
        view.stats!!.lastClose shouldBe BigDecimal("296.4")
        view.stats.dayChange shouldBe null
        view.sessionPair(date("2026-10-30")) shouldBe null
    }

    private fun given(ofzYield: String = "15.81") {
        known.values.forEach(instruments::upsert)
        store.bars.saveAll(
            listOf(
                bar("SBER", "TQBR", "2026-10-29", "294.45"),
                bar("SBER", "TQBR", "2026-10-30", "296.4"),
                bar("SU26233RMFS5", "TQOB", "2026-10-26", "56.5", QuoteUnit.PERCENT_OF_NOMINAL, ofzYield),
                bar("MCFTR", "RTSI", "2026-10-28", "7283.1", QuoteUnit.POINTS),
                bar("MCFTR", "RTSI", "2026-10-30", "7244.19", QuoteUnit.POINTS),
            ),
        )
        store.securityInfo.upsert(SecurityInfo("SBER", "484", null, null, false, false, fetchedAt))
        store.securityInfo.upsert(SecurityInfo("SU26233RMFS5", "1228", null, null, false, false, fetchedAt))
        store.bondSchedules.upsert(ofzSchedule)
        store.bondSchedules.upsert(corpSchedule)
        store.keyRates.saveAll(listOf(KeyRate(date("2026-10-30"), BigDecimal("14"))))
        store.fxRates.saveAll(listOf(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761"))))
        snapshots.save(snapshot.copy(tradingDate = date("2026-10-28"), takenAt = now.minusSeconds(2 * 86400L), totalValue = rub("45000")))
        snapshots.save(snapshot.copy(tradingDate = date("2026-10-29"), takenAt = now.minusSeconds(1 * 86400L), totalValue = rub("46000")))
        snapshots.save(snapshot.copy(totalValue = rub("1"))) // replaced by the analysed snapshot of the same date
        operations.saveAll(
            listOf(
                operation("in-1", "2025-01-10T09:00:00Z", OperationType.INPUT, "50000"),
                operation("out-1", "2025-12-01T09:00:00Z", OperationType.OUTPUT, "-1000"),
                operation("buy-1", "2026-03-02T09:00:00Z", OperationType.BUY, "-4200", SBER, "15"),
                operation("fee-1", "2026-03-02T09:00:00Z", OperationType.BROKER_FEE, "-10"),
                operation("in-2", "2026-05-05T09:00:00Z", OperationType.INPUT, "1000", state = OperationState.CANCELED),
                operation("sell-1", "2026-06-01T09:00:00Z", OperationType.SELL, "1500", SBER, "5"),
                operation("cpn-1", "2026-07-29T09:00:00Z", OperationType.COUPON, "30.42", ofz),
            ),
        )
    }

    private fun balance(daysAgo: Long, amount: String) = snapshot.copy(
        tradingDate = snapshot.tradingDate.minusDays(daysAgo), takenAt = now.minusSeconds(daysAgo * 86400),
        cash = rub(amount), totalValue = rub(amount), positions = emptyList(), operationsSynced = true,
    )

    private fun both(current: PortfolioSnapshot): List<AccountAnalysis> {
        val input = sync.copy(snapshot = current, consistency = PortfolioConsistency.check(current, known))
        return listOf(analysis.analyze(input), analysis.analyzeForDigest(input, policySource.load(), overridesSource.load(), now))
    }

    @Test
    fun `both reports start at first positive balance after empty account and use identical closes`() {
        snapshots.save(balance(3, "0"))
        snapshots.save(balance(2, "100"))
        snapshots.save(balance(1, "90"))
        store.bars.saveAll(listOf(bar("MCFTR", "RTSI", "2026-10-28", "100", QuoteUnit.POINTS),
            bar("MCFTR", "RTSI", "2026-10-29", "120", QuoteUnit.POINTS)))
        val reports = both(balance(0, "95"))
        reports.forEach {
            it.returns.twr?.from shouldBe date("2026-10-28")
            it.returns.twr?.totalReturn shouldBe Ratio.ofPercent("-5")
            it.returns.twr?.maxDrawdown shouldBe Ratio.ofPercent("-10")
            it.returns.twr?.currentDrawdown shouldBe Ratio.ofPercent("-5")
            it.returns.mcftr shouldBe null
        }
        reports.first().comparison shouldBe reports.last().comparison
    }

    @Test
    fun `both reports stop at failed sync and never compute on missing current total`() {
        snapshots.save(balance(2, "80"))
        snapshots.save(balance(1, "100").copy(operationsSynced = false))
        both(balance(0, "110")).forEach { it.returns.twr?.from shouldBe date("2026-10-29") }
        both(balance(0, "110").copy(operationsSynced = false)).forEach { it.returns.twr shouldBe null }
        operations.saveAll(listOf(operation("in", "2025-01-10T09:00:00Z", OperationType.INPUT, "100")))
        both(balance(0, "0").copy(totalValueObserved = false)).forEach {
            it.returns.twr shouldBe null
            it.returns.xirr shouldBe null
        }
    }

    @Test
    fun `both reports reconcile pre-flag balances without promoting source flags or counting income as deposits`() {
        val first = balance(4, "100").copy(totalValueObserved = false, cashObserved = false, operationsSynced = false)
        val middle = balance(1, "150").copy(operationsSynced = false)
        snapshots.flags = SnapshotFlags(first.takenAt.plusSeconds(1), middle.takenAt.plusSeconds(1))
        snapshots.save(first)
        snapshots.save(middle)
        operations.saveAll(listOf(
            operation("at-start", first.takenAt.toString(), OperationType.INPUT, "999"),
            operation("late", first.takenAt.plusSeconds(20).toString(), OperationType.OTHER, "60").copy(rawType = "OPERATION_TYPE_INP_MULTI"),
            operation("out", middle.takenAt.toString(), OperationType.OUTPUT, "-20"),
            operation("coupon", middle.takenAt.toString(), OperationType.COUPON, "10"),
            operation("cancel", middle.takenAt.toString(), OperationType.INPUT, "9", state = OperationState.CANCELED),
            operation("tax", now.toString(), OperationType.TAX, "-3"),
            operation("future", now.plusSeconds(1).toString(), OperationType.INPUT, "999"),
        ))
        both(balance(0, "147")).forEach { report ->
            val result = report.comparison!!
            result.twr?.from shouldBe first.tradingDate
            result.twr?.totalReturn shouldBe Ratio.ofPercent("7.8")
            result.twr?.maxDrawdown shouldBe Ratio.ofPercent("-2")
            result.links.first().start shouldBe first
            result.links.first().end shouldBe middle
            result.links.first().traded(SBER) shouldBe true
            result.recovered shouldBe true
            result.sparse shouldBe true
            result.deposits shouldBe rub("60")
            result.withdrawals shouldBe rub("-20")
            result.profit shouldBe rub("7")
            result.links.last().profit shouldBe rub("-3")
            result.links.last().rate shouldBe Ratio.ofPercent("-2")
        }
        snapshots.flags = snapshots.flags.copy(operations = middle.takenAt)
        both(balance(0, "147")).forEach { it.returns.twr?.from shouldBe middle.tradingDate }
    }

    @Test
    fun `unreconciled or ambiguous legacy intervals never extend the usable suffix`() {
        val a = balance(2, "100").copy(totalValueObserved = false, cashObserved = false, operationsSynced = false)
        val b = balance(1, "100").copy(operationsSynced = false)
        val c = balance(0, "100")
        val flags = SnapshotFlags(b.takenAt, now)
        fun start(first: PortfolioSnapshot = a, ops: List<Operation> = emptyList()) =
            SnapshotComparison.of(c, listOf(first, b), ops, store, null, flags)?.twr?.from
        start() shouldBe a.tradingDate
        listOf(a.copy(accountId = 2), a.copy(cash = rub("101")), a.copy(totalValue = rub("99")),
            a.copy(takenAt = now), a.copy(cash = usd("100")), a.copy(cashObserved = true),
            a.copy(totalValue = rub("0")), a.copy(operationsSynced = true)).forEach { start(it) shouldBe b.tradingDate }
        val move = operation("op", b.takenAt.toString(), OperationType.OTHER, "0")
        listOf(move, move.copy(type = OperationType.BUY), move.copy(type = OperationType.INPUT, amount = usd("1")),
            move.copy(type = OperationType.DIVIDEND, amount = rub("1"))).forEach { start(ops = listOf(it)) shouldBe b.tradingDate }
    }

    @Test
    fun `legacy checks use stored totals and available accrual without inventing a missing amount`() {
        val bond = snapshot.positions[1].copy(marketValue = rub("90"), currentPrice = rub("90"), accruedInterest = null)
        val old = balance(1, "100").copy(positions = listOf(bond), cash = rub("10"),
            totalValueObserved = false, cashObserved = false, operationsSynced = false)
        val current = balance(0, "102").copy(positions = listOf(bond.copy(accruedInterest = rub("2"))), cash = rub("10"))
        val flags = SnapshotFlags(now, now)
        fun chain(first: PortfolioSnapshot) = SnapshotComparison.of(current, listOf(first), emptyList(), store, null, flags)
        chain(old)?.twr?.totalReturn shouldBe Ratio.ofPercent("2")
        chain(old.copy(totalValue = rub("102"))) shouldBe null
        listOf(bond.copy(currentPrice = null), bond.copy(accruedInterest = usd("2")), bond.copy(quantity = BigDecimal.TEN),
            bond.copy(instrumentUid = SBER)).forEach { chain(old.copy(positions = listOf(it))) shouldBe null }
    }

    @Test
    fun `a negative pre-flow value drops only the bad prefix and no base means no return`() {
        snapshots.save(balance(2, "100"))
        snapshots.save(balance(1, "50"))
        operations.saveAll(listOf(operation("in", balance(1, "50").takenAt.toString(), OperationType.INPUT, "60")))
        both(balance(0, "55")).forEach { it.returns.twr?.totalReturn shouldBe Ratio.ofPercent("10") }
        snapshots.save(balance(1, "0"))
        both(balance(0, "0")).forEach { it.returns.twr shouldBe null }
        both(balance(0, "55")).forEach { it.returns.twr shouldBe null }
    }

    private fun BigDecimal.shouldBeNear(expected: String, tolerance: String) {
        withClue("${toPlainString()} vs $expected") {
            ((this - BigDecimal(expected)).abs() <= BigDecimal(tolerance)) shouldBe true
        }
    }

    private fun usd(amount: String) = Money.of(amount, CurrencyCode.USD)

    private fun cny(amount: String) = Money.of(amount, CurrencyCode.CNY)

    @Test
    fun `daily registry checks deduplicate real held issues and never change policy eligibility`() {
        val isin = "RU0000000011"
        val bond = known.getValue(corp).copy(isin = isin, sector = null)
        val held = sync.copy(instruments = known + (corp to bond))
        val other = held.copy(instruments = known + (corp to bond.copy(isin = "RU0000000029")))
        val dfa = other.copy(account = account.copy(brokerType = BrokerAccountType.DFA))
        val calls = mutableListOf<String>()
        val checks = mutableMapOf<String, ru.enzolu.invest.domain.market.RatingCheck>()
        val repository = object : ru.enzolu.invest.domain.port.IssueRatingRepository {
            override fun reserveAgencyQuery(weekStart: java.time.LocalDate) = error("unexpected research")
            override fun append(check: ru.enzolu.invest.domain.market.RatingCheck) { checks[check.isin] = check }
            override fun latest(isins: Set<String>, asOf: Instant) = checks.filterKeys { it in isins }
            override fun lastSuccessfulAt(isins: Set<String>, asOf: Instant) = error("unexpected status read")
        }
        val row = ru.enzolu.invest.domain.market.IssueRating("Agency", "AAA(RU)", date("2026-10-29"), "TBND", "NW")
        val source = ru.enzolu.invest.domain.port.IssueRatingSource { code, _ ->
            calls += code
            if (code != isin) throw ru.enzolu.invest.domain.port.MarketDataException("unavailable")
            listOf(row)
        }
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val collector = ru.enzolu.invest.digest.collect.IssueRatingSync(source, repository, clock)
        collector.refresh(listOf(held, held, dfa))
        calls shouldBe listOf(isin)
        collector.refresh(listOf(held, other)) shouldBe mapOf(ru.enzolu.invest.domain.port.RatingStage.SEARCH_FAILED to 1)
        calls shouldBe listOf(isin, "RU0000000029")
        checks.getValue("RU0000000029").rows shouldBe null
        val result = PortfolioAnalysis(store, operations, snapshots, instruments, clock, policySource, overridesSource, repository).analyze(held)
        result.registryRatings.getValue(corp).rows shouldBe listOf(row)
        result.profiles.getValue(corp).rating shouldBe null
        result.policy!!.deviations.any { it is ru.enzolu.invest.analytics.policy.RatingUnknownHeld && it.uid == corp } shouldBe true
    }

    @Test
    fun `positions get statistics, freshness and bond metrics`() {
        given()

        val result = analysis.analyze(sync)
        val views = result.positions.associateBy { it.position.instrumentUid }

        views.getValue(SBER).stats!!.lastClose shouldBe BigDecimal("296.4")
        views.getValue(SBER).freshness shouldBe Freshness.FRESH
        views.getValue(SBER).bond shouldBe null

        val ofzView = views.getValue(ofz)
        ofzView.freshness shouldBe Freshness.LAGGING
        val metrics = ofzView.bond!!.metrics.shouldBeInstanceOf<FixedBondMetrics>()
        metrics.ytm.value.shouldBeNear("0.158279126523", "1e-9")
        ofzView.bond.moexYieldPercent shouldBe BigDecimal("15.81")
        ofzView.bond.yieldMismatch shouldBe null
        ofzView.bond.info!!.emitterId shouldBe "1228"

        val corpView = views.getValue(corp)
        corpView.freshness shouldBe Freshness.NO_DATA
        corpView.bond!!.metrics.shouldBeInstanceOf<FloaterMetrics>().nextCoupon shouldBe date("2026-11-06")

        views.getValue(trur).series shouldBe null
        views.getValue(trur).freshness shouldBe Freshness.NO_DATA
    }

    @Test
    fun `allocation, events, rate sensitivity and cash cost`() {
        given()

        val result = analysis.analyze(sync)

        result.allocation!!.byIssuer.map { it.key } shouldContainAll listOf("484", "1228")
        result.fxDate shouldBe date("2026-10-30")
        result.events shouldContainExactly listOf(BondEvent(date("2026-11-06"), EventKind.COUPON, corp, rub("27.18")))
        result.rateSensitivity.missing shouldBe emptyList()
        result.rateSensitivity.total.isNegative() shouldBe true
        result.cashCost!!.perYear shouldBe rub("5971.0658")
    }

    @Test
    fun `FIFO marks held fund without trades and unknown historical trade without counting later sales`() {
        given()
        val unknown = InstrumentUid("uncatalogued")
        operations.saveAll(listOf(
            operation("missing", now.minusSeconds(1).toString(), OperationType.BUY, "-10", unknown, "1"),
            operation("late", now.plusSeconds(1).toString(), OperationType.SELL, "500", SBER, "1"),
        ))
        val result = analysis.analyze(sync)
        result.realized.total shouldBe rub("100")
        result.realized.unmatched.toSet() shouldBe setOf(trur, unknown)
    }

    @Test
    fun `confirmed replacement ties historic trades to current holding without changing market identity`() {
        given()
        val former = InstrumentUid("former")
        instruments.upsert(known.getValue(trur).copy(uid = former, classCode = "TQTF", ticker = "TRUR"))
        operations.saveAll(listOf(
            operation("old-fund", "2026-03-05T10:00:00Z", OperationType.BUY, "-80", former, "6"),
            operation("new-fund", "2026-10-10T10:00:00Z", OperationType.SELL, "30", trur, "2"),
        ))
        val action = ru.enzolu.invest.analytics.portfolio.InstrumentAction(former, trur,
            Instant.parse("2026-06-05T10:00:00Z"), 2, 1, "synthetic bulletin")
        val service = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC),
            policySource, overridesSource, instrumentActions = InstrumentActionsSource {
                ru.enzolu.invest.analytics.portfolio.InstrumentActions(listOf(action))
            })
        val result = service.analyze(sync)
        result.realized.partial shouldBe false
        result.realized.total shouldBe rub("116.666666667")
        result.realized.appliedActions shouldBe 1
        result.sync.instruments.getValue(trur).classCode shouldBe "SPBRU"
        result.sync.instruments.containsKey(former) shouldBe false
        result.returns.twr shouldBe analysis.analyze(sync).returns.twr
    }

    @Test
    fun `income, realized P&L and returns come from executed operations and stored snapshots`() {
        given()

        val result = analysis.analyze(sync)

        result.incomeTotal.deposits shouldBe rub("50000")
        result.incomeTotal.withdrawals shouldBe rub("-1000")
        result.incomeYear.deposits shouldBe rub("0")
        result.incomeYear.coupons shouldBe rub("30.42")
        result.incomeYear.fees shouldBe rub("-10")
        result.realized.total shouldBe rub("100")

        result.returns.xirr!!.value.shouldBeNear("-0.007789762289", "1e-11")
        val twr = result.returns.twr!!
        twr.from shouldBe date("2026-10-28")
        twr.to shouldBe date("2026-10-30")
        twr.totalReturn.value.shouldBeNear("0.073492444444", "1e-11")
        result.returns.mcftr shouldBe Ratio(BigDecimal("7244.19").divide(BigDecimal("7283.1"), MathContext.DECIMAL128) - BigDecimal.ONE)
    }

    @Test
    fun `bond metrics are taken on the T+1 settlement date that the T-API accrued interest refers to`() {
        given()

        val ofzView = analysis.analyze(sync).positions.single { it.position.instrumentUid == ofz }

        // The snapshot is of Friday 2026-10-30: its trades settle on Monday 2026-11-02. A coupon paid on the
        // settlement date goes to the seller, so counting it from the trade date overstates the yield.
        ofzView.bond!!.metrics shouldBe BondMath.metrics(ofzSchedule, false, date("2026-11-02"), BigDecimal("582.69"))
    }

    @Test
    fun `a MOEX yield far from ours is flagged and a bond without a schedule has no metrics`() {
        given(ofzYield = "17.5")
        val withoutSchedule = inMemoryMarketStore()

        val flagged = analysis.analyze(sync).positions.single { it.position.instrumentUid == ofz }.bond!!
        flagged.yieldMismatch!!.value.shouldBeNear("-1.6720873", "1e-6")

        val bare = PortfolioAnalysis(withoutSchedule, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC), policySource, overridesSource).analyze(sync)
        bare.positions.single { it.position.instrumentUid == ofz }.bond!!.metrics shouldBe null
        bare.rateSensitivity.missing shouldContainExactly listOf(ofz, corp)
        bare.allocation!!.byIssuer.map { it.key } shouldContainAll listOf("SBER", "SU26233RMFS5")
    }

    @Test
    fun `a flow counts in the period of the first snapshot taken at or after it`() {
        // The stored snapshots were taken at 19:05 MSK, the analysed one at 18:30 MSK.
        fun stored(day: String, total: String) =
            snapshot.copy(tradingDate = date(day), takenAt = Instant.parse("${day}T16:05:00Z"), totalValue = rub(total))
        snapshots.save(stored("2026-10-28", "45000"))
        snapshots.save(stored("2026-10-29", "46000"))
        operations.saveAll(
            listOf(
                operation("in-1", "2026-01-12T09:00:00Z", OperationType.INPUT, "40000"),
                // 21:00 MSK on 29 October, after that day's snapshot: in the value of 30 October only.
                operation("in-2", "2026-10-29T18:00:00Z", OperationType.INPUT, "50000"),
                // 19:00 MSK on 30 October, after the analysed snapshot: in no snapshot of the window.
                operation("in-3", "2026-10-30T16:00:00Z", OperationType.INPUT, "7000"),
            ),
        )
        val analysed = snapshot.copy(takenAt = Instant.parse("2026-10-30T15:30:00Z"), totalValue = rub("96700"))

        val returns = analysis.analyze(sync.copy(snapshot = analysed)).returns

        // 46 000 / 45 000 × (96 700 − 50 000) / 46 000 − 1. Counted by Moscow date, the deposit would make the
        // 29 October link negative (46 000 − 50 000) and TWR absent.
        val twr = returns.twr!!
        twr.from shouldBe date("2026-10-28")
        twr.totalReturn.value.shouldBeNear("0.037777777778", "1e-12")
        twr.maxDrawdown shouldBe Ratio.ZERO
        // −40 000 on 2026-01-12, −50 000 on 2026-10-29, +96 700 on 2026-10-30 (Python bisection, ACT/365).
        returns.xirr!!.value.shouldBeNear("0.213530237426", "1e-11")
    }

    @Test
    fun `a bond with accrued interest in another currency has no metrics and is missing from rate sensitivity`() {
        given()
        val mixed = snapshot.copy(
            positions = snapshot.positions.map {
                if (it.instrumentUid == ofz) it.copy(accruedInterest = usd("0.2")) else it
            },
        )

        val result = analysis.analyze(sync.copy(snapshot = mixed))

        result.positions.single { it.position.instrumentUid == ofz }.bond!!.metrics shouldBe null
        result.rateSensitivity.missing shouldContainExactly listOf(ofz)
        result.rateSensitivity.byInstrument.keys shouldBe setOf(corp)
        result.allocation!!.unconverted shouldBe emptyList()
    }

    @Test
    fun `foreign cash is unvalued when no CBR conversion rate exists`() {
        val mixed = snapshot.copy(cash = usd("500"))

        val policy = analysis.analyze(sync.copy(snapshot = mixed)).policy!!

        policy.cashValued shouldBe false
    }

    @Test
    fun `foreign cash is valued when its CBR conversion rate exists`() {
        store.fxRates.saveAll(listOf(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761"))))
        val mixed = snapshot.copy(cash = usd("500"))

        val policy = analysis.analyze(sync.copy(snapshot = mixed)).policy!!

        policy.cashValued shouldBe true
    }

    @Test
    fun `cash opportunity cost and CBR rates apply only to a RUB snapshot`() {
        given()
        val inUsd = snapshot.copy(totalValue = usd("600"), cash = usd("500"))

        val result = analysis.analyze(sync.copy(snapshot = inUsd))

        result.cashCost shouldBe null
        result.fxDate shouldBe null
    }

    @Test
    fun `rate sensitivity takes one exposure per bond at its clean value plus accrued interest`() {
        given()

        val result = analysis.analyze(sync)

        val views = result.positions.associateBy { it.position.instrumentUid }
        val ofzDuration = views.getValue(ofz).bond!!.metrics.shouldBeInstanceOf<FixedBondMetrics>().modifiedYears
        val corpDuration = views.getValue(corp).bond!!.metrics.shouldBeInstanceOf<FloaterMetrics>().durationYears
        result.rateSensitivity.byInstrument shouldBe mapOf(
            ofz to -(rub("582.69") * (ofzDuration * BigDecimal("0.01"))),
            corp to -(rub("2010") * (corpDuration * BigDecimal("0.01"))),
        )
    }

    @Test
    fun `bad or missing data of one instrument leaves only its facts absent`() {
        given()
        val bad = snapshot.copy(
            positions = snapshot.positions.map {
                when (it.instrumentUid) {
                    ofz -> it.copy(accruedInterest = rub("-600")) // dirty price below zero
                    corp -> it.copy(currentPrice = null)
                    // No CNY rate is stored.
                    trur -> Position(trur, BigDecimal("10"), cny("100"), cny("10"), cny("10"), null, cny("0"))
                    else -> it
                }
            },
        )

        val result = analysis.analyze(sync.copy(snapshot = bad))

        val views = result.positions.associateBy { it.position.instrumentUid }
        views.getValue(ofz).bond!!.metrics shouldBe null
        views.getValue(corp).bond!!.metrics shouldBe null
        views.getValue(SBER).stats!!.lastClose shouldBe BigDecimal("296.4")
        result.rateSensitivity.missing shouldContainExactly listOf(ofz, corp)
        result.allocation!!.unconverted shouldContainExactly listOf(trur)
        result.cashCost!!.perYear shouldBe rub("5971.0658")
    }

    @Test
    fun `analysis exposes profiles checks policy commission and benchmark when policy loads`() {
        given()
        val result = analysis.analyze(sync)

        result.profiles.keys shouldBe known.keys
        result.profiles.getValue(SBER).sector shouldBe "financial"
        val view = result.policy!!
        view.load shouldBe ru.enzolu.invest.digest.policy.PolicyLoad.Loaded(testPolicy())
        view.deviations shouldBe emptyList()
        view.overridesErrors shouldBe emptyList()
        view.benchmark shouldBe null // RGBITR has no return series in this fixture.
        view.unvalued shouldBe emptyList()

        val buy = operation("buy-fee-test", "2026-10-01T09:00:00Z", OperationType.BUY, "-1000", SBER, "1")
        operations.saveAll(listOf(buy, buy.copy(brokerOpId = "fee-test", parentBrokerOpId = "buy-fee-test",
            type = OperationType.BROKER_FEE, amount = rub("-10"))))
        val withFee = analysis.analyze(sync)
        withFee.policy!!.commission!!.fees shouldBe rub("10")
    }

    @Test
    fun `policy deviations become local breach and drawdown signals`() {
        given()
        val result = analysis.analyze(sync)
        val policy = result.policy!!.copy(deviations = listOf(
            ru.enzolu.invest.analytics.policy.QualifiedOnlyHeld(SBER),
            ru.enzolu.invest.analytics.policy.DrawdownAlert(Ratio.ofPercent("-20"), Ratio.ofPercent("15")),
        ))

        result.copy(policy = policy).policyResearchSignals() shouldContainExactly listOf(
            PolicyResearchSignal(SBER, "SBER", now.atZone(ZoneOffset.UTC).toLocalDate(), PolicySignalKind.POLICY_BREACH),
            PolicyResearchSignal(null, "Портфель", now.atZone(ZoneOffset.UTC).toLocalDate(), PolicySignalKind.DRAWDOWN),
        )
    }

    @Test
    fun `digest ranking consumes policy signals locally`() {
        given()
        val fixture = DigestRunFixture().modelEligibleInput
        val input = fixture.copy(sheet = fixture.sheet.copy(capturedAt = now), analyses = mapOf("A1" to analysis.analyze(sync)))
        val command = ResearchCommand({ error("unexpected reload") }, policySignals = { analyses, _ ->
            analyses shouldBe listOf(input.analyses.getValue("A1"))
            listOf(PolicyResearchSignal(null, "Портфель", now.atZone(ZoneOffset.UTC).toLocalDate(), PolicySignalKind.DRAWDOWN))
        }) { NewsPage(emptyList(), false) }

        command.digest(input).research.lines.joinToString("\n") shouldContain "просадка"
    }

    @Test
    fun `invalid policy still builds profiles but emits no policy deviations`() {
        given()
        val invalid = PortfolioAnalysis(store, operations, snapshots, instruments, Clock.fixed(now, ZoneOffset.UTC),
            ru.enzolu.invest.digest.policy.PolicySource { ru.enzolu.invest.digest.policy.PolicyLoad.Invalid(listOf("limits.position_share.soft: ошибка")) },
            overridesSource)

        val result = invalid.analyze(sync)

        result.profiles.keys shouldBe known.keys
        val view = result.policy!!
        view.deviations shouldBe emptyList()
        view.load shouldBe ru.enzolu.invest.digest.policy.PolicyLoad.Invalid(listOf("limits.position_share.soft: ошибка"))
    }

    @Test
    fun `non eligible DFA and empty accounts have no policy view`() {
        given()
        val dfa = analysis.analyze(sync.copy(account = account.copy(brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA)))
        val emptySnapshot = snapshot.copy(positions = emptyList(), cash = rub("0"), totalValue = rub("0"))
        val empty = analysis.analyze(sync.copy(snapshot = emptySnapshot))

        dfa.policy shouldBe null
        empty.policy shouldBe null
    }

    @Test
    fun `state reports unresolved instruments and missing profiles as unvalued`() {
        given()
        val profiles = analysis.analyze(sync).profiles
        val (_, withoutCatalogue) = PortfolioStates.of(sync.copy(instruments = sync.instruments - SBER), profiles) { null }
        val (_, withoutProfile) = PortfolioStates.of(sync, profiles - SBER) { null }

        (SBER in withoutCatalogue) shouldBe true
        (SBER in withoutProfile) shouldBe true
    }

    @Test
    fun `RUB T plus one skips November holiday and never prices foreign settlement or uncovered years`() {
        given()
        fun metrics(day: String, foreign: Boolean = false): Any? {
            val positions = snapshot.positions.map {
                if (foreign && it.instrumentUid == ofz) it.copy(currentPrice = usd("567.15"), accruedInterest = usd("15.54")) else it
            }
            val snap = snapshot.copy(tradingDate = date(day), takenAt = Instant.parse(day + "T16:05:00Z"), positions = positions)
            return analysis.analyze(sync.copy(snapshot = snap)).positions.single { it.position.instrumentUid == ofz }.bond!!.metrics
        }
        metrics("2026-11-03") shouldBe BondMath.metrics(ofzSchedule, false, date("2026-11-05"), BigDecimal("582.69"))
        metrics("2027-12-30") shouldBe null
        store.bondSchedules.upsert(ofzSchedule.copy(faceUnit = CurrencyCode.USD))
        metrics("2026-11-03", true) shouldBe null
    }
    @Test
    fun `MCFTR is unavailable without an exact opening even if the ending close exists`() {
        snapshots.save(balance(2, "100"))
        snapshots.save(balance(1, "90"))
        store.bars.saveAll(listOf(bar("MCFTR", "RTSI", "2026-10-29", "100", QuoteUnit.POINTS),
            bar("MCFTR", "RTSI", "2026-10-30", "120", QuoteUnit.POINTS)))
        both(balance(0, "95")).forEach { it.returns.mcftr shouldBe null }
    }
}
