package ru.enzolu.invest.digest.render

import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.analytics.portfolio.CommissionStats
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.analysis.PolicyView
import ru.enzolu.invest.domain.policy.*
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.portfolio.Allocation
import ru.enzolu.invest.analytics.portfolio.BondEvent
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.CashOpportunityCost
import ru.enzolu.invest.analytics.portfolio.EventKind
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.analytics.portfolio.Slice
import ru.enzolu.invest.analytics.returns.TwrResult
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.BondView
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.PositionView
import ru.enzolu.invest.digest.analysis.Returns
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioReportTest {

    /** `_` stands for the no-break space used as grouping separator. */
    private fun nb(text: String) = text.replace('_', ' ')

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    private fun date(text: String) = LocalDate.parse(text)
    private fun pct(percent: String) = Ratio.ofPercent(percent)

    private val now = Instant.parse("2026-10-30T16:05:00Z")
    private val sber = InstrumentUid("sber-uid")
    private val corp = InstrumentUid("corp-uid")
    private val ofz = InstrumentUid("ofz-uid")
    private val trur = InstrumentUid("trur-uid")

    private fun instrument(uid: InstrumentUid, ticker: String, name: String, classCode: String, type: InstrumentType, flags: Set<BondFlag> = emptySet()) =
        Instrument(
            uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = name,
            sector = null, lot = 1, currency = CurrencyCode.RUB,
            nominal = if (type == InstrumentType.BOND) rub("1000") else null, flags = flags, emitterId = null, updatedAt = now,
        )

    private val known = mapOf(
        sber to instrument(sber, "SBER", "Сбербанк", "TQBR", InstrumentType.SHARE),
        corp to instrument(corp, "RU000A10F397", "Флоатер", "TQCB", InstrumentType.BOND, setOf(BondFlag.FLOATING)),
        ofz to instrument(ofz, "SU26233RMFS5", "ОФЗ 26233", "TQOB", InstrumentType.BOND),
        trur to instrument(trur, "TRUR@", "Вечный портфель", "SPBRU", InstrumentType.ETF),
    )

    private val sberPosition = Position(sber, BigDecimal("10"), rub("2964"), rub("296.4"), rub("280"), null, rub("164"))
    private val corpPosition = Position(corp, BigDecimal("2"), rub("2000"), rub("1000"), rub("1000"), rub("10"), rub("0"))
    private val ofzPosition = Position(ofz, BigDecimal("1"), rub("567.15"), rub("567.15"), rub("600"), rub("15.54"), rub("-32.85"))
    private val trurPosition = Position(trur, BigDecimal("10"), rub("100"), rub("10"), rub("10"), null, rub("0"))

    private val snapshot = PortfolioSnapshot(
        accountId = 1, tradingDate = date("2026-10-30"), takenAt = now, totalValue = rub("48307.16"), cash = rub("42650.47"),
        positions = listOf(sberPosition, corpPosition, ofzPosition, trurPosition),
    )

    private val account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true)

    private fun stats(date: String, close: String, change: String?) =
        InstrumentStats(date(date), BigDecimal(close), change?.let(::pct), null, null, null, null)

    private fun slice(key: String, label: String, percent: String) = Slice(key, label, rub("1"), pct(percent))

    private val emptyIncome = CashFlowSummary(rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), rub("0"), 0)

    private val allocation = Allocation(
        total = rub("48307.16"),
        byClass = listOf(slice("CASH", "CASH", "88.29"), slice("SHARE", "SHARE", "6.14"), slice("BOND", "BOND", "5.37"), slice("ETF", "ETF", "0.21")),
        bySector = listOf(slice("CASH", "CASH", "88.29"), slice("financial", "financial", "6.14"), slice("government", "government", "5.37"), slice("UNKNOWN", "UNKNOWN", "0.21")),
        byCurrency = listOf(slice("RUB", "RUB", "100")),
        byIssuer = listOf(
            slice("CASH", "CASH", "88.29"), slice("484", "SBER", "6.14"), slice("X1", "RU000A10F397", "4.16"),
            slice("1228", "SU26233RMFS5", "1.21"), slice("TRUR@", "TRUR@", "0.19"), slice("X2", "AAA, BBB", "0.01"),
        ),
        unconverted = emptyList(),
    )

    private val fullAnalysis = AccountAnalysis(
        sync = AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, known), known, 0),
        positions = listOf(
            PositionView(sberPosition, known[sber], MarketSeries(MoexMarket.SHARES, "TQBR", "SBER"),
                stats("2026-10-30", "296.4", "0.66"), Freshness.FRESH, null),
            PositionView(corpPosition, known[corp], MarketSeries(MoexMarket.BONDS, "TQCB", "RU000A10F397"), null, Freshness.NO_DATA,
                BondView(null, null, FloaterMetrics(date("2026-11-06"), BigDecimal("0.019178")), null, null)),
            PositionView(ofzPosition, known[ofz], MarketSeries(MoexMarket.BONDS, "TQOB", "SU26233RMFS5"),
                stats("2026-10-26", "56.5", "0.1"), Freshness.LAGGING,
                BondView(
                    null,
                    SecurityInfo("SU26233RMFS5", "1228", null, null, hasDefault = false, hasTechnicalDefault = true, fetchedAt = now),
                    FixedBondMetrics(YieldBasis.MATURITY, date("2035-07-18"), Ratio(BigDecimal("0.1580462207")), BigDecimal("6.006429"), BigDecimal("5.186692")),
                    BigDecimal("17.5"),
                    Pp(BigDecimal("-1.6953779")),
                )),
            PositionView(trurPosition, known[trur], null, null, Freshness.NO_DATA, null),
        ),
        allocation = allocation,
        fxDate = date("2026-10-30"),
        incomeTotal = CashFlowSummary(rub("50000"), rub("-1000"), rub("30.42"), rub("0"), rub("0"), rub("-10"), rub("0"), rub("-5"), 1),
        incomeYear = CashFlowSummary(rub("0"), rub("0"), rub("30.42"), rub("0"), rub("0"), rub("-10"), rub("0"), rub("0"), 0),
        realized = RealizedReport(rub("100"), emptyList(), emptyList()),
        returns = Returns(
            xirr = pct("-0.78"),
            twr = TwrResult(date("2026-10-28"), date("2026-10-30"), pct("7.3492"), pct("-0.98"), Ratio.ZERO),
            mcftr = pct("-0.534"),
        ),
        events = listOf(BondEvent(date("2026-11-06"), EventKind.COUPON, corp, rub("27.18"))),
        rateSensitivity = RateSensitivity(rub("-30.62"), emptyMap(), emptyList()),
        cashCost = CashOpportunityCost(rub("42650.47"), KeyRate(date("2026-10-30"), BigDecimal("14")), rub("5971.0658"), rub("497.588816667")),
    )

    /** An account with only [snapshot] and no metrics. */
    private fun bareAnalysis(snapshot: PortfolioSnapshot, realized: RealizedReport = RealizedReport(rub("0"), emptyList(), emptyList())) =
        AccountAnalysis(
            sync = AccountSync(account, snapshot, PortfolioConsistency.check(snapshot, known), known, 0),
            positions = emptyList(),
            allocation = null,
            fxDate = null,
            incomeTotal = emptyIncome,
            incomeYear = emptyIncome,
            realized = realized,
            returns = Returns(null, null, null),
            events = emptyList(),
            rateSensitivity = RateSensitivity(rub("0"), emptyMap(), emptyList()),
            cashCost = null,
        )

    private val report = PortfolioReport(PortfolioRenderer())

    @Test
    fun `unavailable foreign cash flow valuation is explained alongside the independent TWR`() {
        val analysis = fullAnalysis.copy(returns = fullAnalysis.returns.copy(xirr = null, unpricedExternalFlow = true))
        val text = report.render(listOf(analysis), stale = false)
        text shouldContain "XIRR с первой операции: нет подтверждённого эквивалента перевода в валюте счёта"
        text shouldContain "TWR"
    }

    @Test
    fun `full account report`() {
        report.render(listOf(fullAnalysis), stale = false) shouldBe nb(
            """
            <b>Портфель</b>

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 48_307,16 ₽ · деньги: 42_650,47 ₽
            • SBER Сбербанк — 10 шт · 2_964,00 ₽ · 6,1 % · P&amp;L +164,00 ₽ · день +0,7 %
            • RU000A10F397 Флоатер — 2 шт · 2_000,00 ₽ + НКД 10,00 ₽ · 4,2 % · P&amp;L 0,00 ₽ · флоатер, D≈0,02 · история: нет данных
            • SU26233RMFS5 ОФЗ 26233 — 1 шт · 567,15 ₽ + НКД 15,54 ₽ · 1,2 % · P&amp;L -32,85 ₽ · YTM 15,80 % · D 5,19 · ⚠️ MOEX 17,50 % · закрытие 26.10.2026 · ⚠️ технический дефолт
            • TRUR@ Вечный портфель — 10 шт · 100,00 ₽ · 0,2 % · P&amp;L 0,00 ₽ · вне MOEX
            <b>Структура</b>
            Классы: Деньги 88,3 % · Акции 6,1 % · Облигации 5,4 % · Фонды 0,2 %
            Секторы: Деньги 88,3 % · финансы 6,1 % · госбумаги 5,4 % · не указан 0,2 %
            Эмитенты: Деньги 88,3 % · SBER 6,1 % · RU000A10F397 4,2 % · SU26233RMFS5 1,2 % · TRUR@ 0,2 % · остальные 0,0 %
            Валюты: RUB 100,0 %
            <b>Доходность</b>
            XIRR с первой операции: -0,8 % годовых
            Период: 28.10.2026 → 30.10.2026
            TWR: +7,35 % · MCFTR -0,53 %
            По снимкам: просадка сейчас 0,00 %, максимальная -0,98 %
            <b>Доходы и расходы</b>
            С начала года: купоны 30,42 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии -10,00 ₽ · налоги 0,00 ₽
            За всё время: пополнения 50_000,00 ₽ · выводы -1_000,00 ₽ · купоны 30,42 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии -10,00 ₽ · налоги 0,00 ₽ · прочее -5,00 ₽
            ⚠️ Не учтены операции в другой валюте: 1
            Реализованный результат по акциям и фондам (FIFO, без комиссий): +100,00 ₽
            <b>Облигации</b>
            При росте ставок на 1 п.п.: -30,62 ₽
            Ближайшие 14 дней: 06.11 купон RU000A10F397 27,18 ₽
            <b>Деньги</b>
            Упущенный доход по ключевой ставке 14 % (оценка): 497,59 ₽ в месяц, 5_971,07 ₽ в год
            """.trimIndent(),
        )
    }

    @Test
    fun `account without positions or market data`() {
        val bare = PortfolioSnapshot(1, date("2026-10-30"), now, rub("1000"), rub("1000"), emptyList())
        val analysis = bareAnalysis(bare, RealizedReport(rub("0"), emptyList(), listOf(InstrumentUid("gazp-uid"))))

        report.render(listOf(analysis), stale = true) shouldBe nb(
            """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 1_000,00 ₽ · деньги: 1_000,00 ₽
            <b>Доходность</b>
            XIRR с первой операции: нет данных
            Недостаточно данных для TWR.
            <b>Доходы и расходы</b>
            С начала года: купоны 0,00 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии 0,00 ₽ · налоги 0,00 ₽
            За всё время: пополнения 0,00 ₽ · выводы 0,00 ₽ · купоны 0,00 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии 0,00 ₽ · налоги 0,00 ₽
            Реализованный результат по акциям и фондам (FIFO, без комиссий): нет данных
            ⚠️ Не удалось сверить историю: 1 без названия.
            <b>Деньги</b>
            Упущенный доход по ключевой ставке: нет данных
            """.trimIndent(),
        )
    }

    @Test
    fun `partial FIFO is a subtotal and invalid evidence is not zero or raw source text`() {
        val bare = PortfolioSnapshot(1, date("2026-10-30"), now, rub("1000"), rub("1000"), emptyList())
        val uid = InstrumentUid("private-old")
        val matched = ru.enzolu.invest.analytics.portfolio.RealizedPnl(InstrumentUid("ok"), rub("10"))
        val partial = RealizedReport(rub("10"), listOf(matched), listOf(uid), 2, setOf(uid), 1)
        fun render(value: RealizedReport) = report.render(listOf(bareAnalysis(bare, value)), stale = false)
        val text = render(partial)
        text shouldContain "частичный итог +10,00 ₽"
        text shouldContain "без идентификатора: 2"
        text shouldContain "возможная смена UID"
        text shouldContain "Учтено преобразований: 1"
        text shouldNotContain "private-old"
        render(partial.copy(unavailable = true)) shouldContain "FIFO, без комиссий): нет данных"
    }

    @Test
    fun `empty holdings do not hide closed lots or a partial history`() {
        val empty = PortfolioSnapshot(1, date("2026-10-30"), now, rub("0"), rub("0"), emptyList(), operationsSynced = true)
        val result = ru.enzolu.invest.analytics.portfolio.RealizedPnl(InstrumentUid("sold"), rub("12"))
        val analysis = bareAnalysis(empty, RealizedReport(rub("12"), listOf(result), emptyList(), missingUidCount = 1))
        val text = report.render(listOf(analysis), stale = false)
        text shouldContain "счёт пуст"
        text shouldContain "частичный итог +12,00 ₽"
        text shouldContain "операций без идентификатора: 1"
    }

    @Test
    fun `an empty account is one line without sections`() {
        val empty = PortfolioSnapshot(1, date("2026-10-30"), now, rub("0"), rub("0"), emptyList())

        val unpriced = bareAnalysis(empty).copy(returns = Returns(null, null, null, unpricedExternalFlow = true))
        report.render(listOf(unpriced), stale = false) shouldContain "нет подтверждённого эквивалента перевода"
        report.render(listOf(bareAnalysis(empty)), stale = false) shouldBe "<b>Портфель</b>\n\n<b>Брокерский счёт</b> · счёт пуст"
    }

    @Test
    fun `no accounts`() {
        report.render(emptyList(), stale = false) shouldBe "<b>Портфель</b>\nСчетов нет."
    }

    @Test
    fun `signed money`() {
        RuFormat.signedMoney(rub("164")) shouldBe "+164,00 ₽"
        RuFormat.signedMoney(rub("-32.85")) shouldBe "-32,85 ₽"
        RuFormat.signedMoney(rub("0")) shouldBe "0,00 ₽"
    }

    @Test
    fun `offer yield, stale close, default flag and partial data`() {
        val offerBond = PositionView(
            ofzPosition, known[ofz], MarketSeries(MoexMarket.BONDS, "TQOB", "SU26233RMFS5"),
            stats("2026-10-20", "56.5", "0.1"), Freshness.STALE,
            BondView(
                null,
                SecurityInfo("SU26233RMFS5", "1228", null, null, hasDefault = true, hasTechnicalDefault = false, fetchedAt = now),
                FixedBondMetrics(YieldBasis.OFFER, date("2026-11-12"), Ratio(BigDecimal("0.21")), BigDecimal("0.04"), BigDecimal("0.033")),
                null,
                null,
            ),
        )
        val analysis = fullAnalysis.copy(
            positions = fullAnalysis.positions.map { if (it.position.instrumentUid == ofz) offerBond else it },
            allocation = allocation.copy(unconverted = listOf(trur, InstrumentUid("x<y"))),
            returns = fullAnalysis.returns.copy(mcftr = null),
            events = listOf(BondEvent(date("2026-11-12"), EventKind.OFFER, ofz, null)),
            rateSensitivity = RateSensitivity(rub("-1.5"), emptyMap(), listOf(corp)),
        )

        val text = report.render(listOf(analysis), stale = false)

        text shouldContain "\n• SU26233RMFS5 ОФЗ 26233 — 1 шт · 567,15 ₽ + НКД 15,54 ₽ · 1,2 % · P&amp;L -32,85 ₽ · " +
            "YTM к оферте 12.11.2026 21,00 % · D 0,03 · ⚠️ закрытие 20.10.2026 · ⚠️ дефолт\n"
        text shouldContain "\n⚠️ Без курса ЦБ, не учтены: TRUR@, x&lt;y\n"
        text shouldContain "\nTWR: +7,35 % · MCFTR нет данных\nПо снимкам: просадка сейчас 0,00 %, максимальная -0,98 %\n"
        text shouldContain "\nПри росте ставок на 1 п.п.: -1,50 ₽ (без метрик: RU000A10F397)\n"
        text shouldContain "\nБлижайшие 14 дней: 12.11 оферта SU26233RMFS5 сумма не объявлена\n"
    }

    @Test
    fun `bond with accrued interest in another currency has no weight and no metrics`() {
        val position = Position(ofz, BigDecimal("1"), rub("567.15"), rub("567.15"), rub("600"), Money.of("0.2", CurrencyCode.USD), null)
        val foreignAccrued = PortfolioSnapshot(1, date("2026-10-30"), now, rub("1567.15"), rub("1000"), listOf(position))
        val analysis = bareAnalysis(foreignAccrued).copy(
            positions = listOf(
                PositionView(position, known[ofz], MarketSeries(MoexMarket.BONDS, "TQOB", "SU26233RMFS5"),
                    stats("2026-10-30", "56.5", "0.1"), Freshness.FRESH, BondView(null, null, null, null, null)),
            ),
            rateSensitivity = RateSensitivity(rub("0"), emptyMap(), listOf(ofz)),
        )

        val text = report.render(listOf(analysis), stale = false)

        text shouldContain "\n• SU26233RMFS5 ОФЗ 26233 — 1 шт · 567,15 ₽ + НКД 0,20 $ · день +0,1 % · YTM нет данных\n"
        text shouldContain "\nИтог не сверен: есть позиции в валюте, нужны курсы ЦБ.\n"
        text shouldContain "\nПри росте ставок на 1 п.п.: 0,00 ₽ (без метрик: SU26233RMFS5)\nБлижайшие 14 дней: событий нет\n"
    }

    @Test
    fun `currencies are shown by code, with the CBR rate date when there are several`() {
        val analysis = fullAnalysis.copy(
            allocation = allocation.copy(byCurrency = listOf(slice("RUB", "RUB", "90"), slice("USD", "USD", "10"))),
        )

        report.render(listOf(analysis), stale = false) shouldContain "\nВалюты: RUB 90,0 % · USD 10,0 % (курсы ЦБ на 30.10.2026)\n"
    }

    @Test
    fun `allocation keys and labels are escaped`() {
        val analysis = fullAnalysis.copy(
            allocation = allocation.copy(
                bySector = listOf(slice("oil&gas", "oil&gas", "100")),
                byIssuer = listOf(slice("X3", "<A>, B&C", "100")),
                byCurrency = listOf(slice("<RUB>", "<RUB>", "100")),
            ),
        )

        val text = report.render(listOf(analysis), stale = false)

        text shouldContain "\nСекторы: oil&amp;gas 100,0 %\n"
        text shouldContain "\nЭмитенты: &lt;A&gt;, B&amp;C 100,0 %\n"
        text shouldContain "\nВалюты: &lt;RUB&gt; 100,0 %\n"
    }

    @Test
    fun `cash section is omitted without cash`() {
        val noCash = PortfolioSnapshot(1, date("2026-10-30"), now, rub("0"), rub("0"), emptyList())

        report.render(listOf(bareAnalysis(noCash)), stale = false) shouldNotContain "<b>Деньги</b>"
    }

    private fun draftPolicy(status: PolicyStatus = PolicyStatus.DRAFT) = InvestmentPolicy(
        status = status,
        strategic = Strategic(
            horizonYears = 5, riskProfile = RiskProfile.MODERATE,
            contributions = Contributions(BigDecimal("10000"), 10),
            allocation = linkedMapOf(
                AssetClass.SHARES to Band(pct("50"), pct("10")),
                AssetClass.BONDS to Band(pct("30"), pct("10")),
                AssetClass.FUNDS to Band(pct("10"), pct("5")),
                AssetClass.CASH to Band(pct("10"), pct("5")),
            ),
            maxDrawdownAlert = pct("15"),
            rebalancing = Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH),
        ),
        limits = Limits(
            positionShare = LimitLevels(pct("8"), pct("12")),
            issuerShare = LimitLevels(pct("12"), pct("18")),
            sectorShare = LimitLevels(pct("25"), pct("35")),
            factorShare = mapOf(FactorTag.BANKS to LimitLevels(pct("20"), pct("30"))),
            trancheShareOfCash = LimitLevels(pct("10"), pct("20")),
            minCashShareAfterPlan = pct("5"),
            liquidity = LiquidityLimits(BigDecimal("10000000"), BigDecimal("1000000")),
            credit = CreditLimits(CreditRating.parse("A-")!!,
                setOf(BondFeature.SUBORDINATED, BondFeature.PERPETUAL, BondFeature.STRUCTURED, BondFeature.DEFAULTED),
                pct("30"), pct("5")),
            commissionRate = Ratio(BigDecimal("0.0004")),
        ),
        tactical = Tactical(
            minConfidence = mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM),
            stagedBuying = StagedBuying(3, 5), buyOnDipsDrawdownFrom20dHigh = pct("5"),
            preCatalystBuy = PreCatalystBuy(true, Confidence.HIGH),
            averagingDown = AveragingDown(true, pct("10"), 30, 2),
            thesisReviewOn = setOf(ThesisReviewEvent.REPORT, ThesisReviewEvent.DIVIDEND_CHANGE,
                ThesisReviewEvent.INVALIDATION, ThesisReviewEvent.REVIEW_DUE),
        ),
        universe = Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true,
            setOf(CurrencyCode.RUB), 5, 2, 60, emptySet()),
        rules = emptyList(),
    )

    @Test
    fun `policy view renders draft section and benchmark on TWR line`() {
        val loaded = draftPolicy()
        val policy = PolicyView(
            load = PolicyLoad.Loaded(loaded),
            overridesErrors = emptyList(),
            deviations = listOf(AllocationBreach(AssetClass.BONDS, pct("5.37"), Band(pct("30"), pct("10")))),
            factorExposure = linkedMapOf(
                FactorTag.BANKS to pct("9.8"), FactorTag.RATE_SENSITIVE to pct("30.5"),
                FactorTag.EXPORTERS to pct("6"), FactorTag.OIL_EXPORTERS to pct("2.7"),
            ),
            commission = CommissionStats(
                days = 90, fees = rub("1"), tradeVolume = rub("2500"), rate = Ratio(BigDecimal("0.0004")),
                byType = mapOf(InstrumentType.SHARE to Ratio(BigDecimal("0.0004"))),
            ),
            benchmark = pct("-1.1"),
            unvalued = emptyList(),
        )

        report.render(listOf(fullAnalysis.copy(policy = policy)), stale = false) shouldBe nb(
            """
            <b>Портфель</b>

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 48_307,16 ₽ · деньги: 42_650,47 ₽
            • SBER Сбербанк — 10 шт · 2_964,00 ₽ · 6,1 % · P&amp;L +164,00 ₽ · день +0,7 %
            • RU000A10F397 Флоатер — 2 шт · 2_000,00 ₽ + НКД 10,00 ₽ · 4,2 % · P&amp;L 0,00 ₽ · флоатер, D≈0,02 · история: нет данных
            • SU26233RMFS5 ОФЗ 26233 — 1 шт · 567,15 ₽ + НКД 15,54 ₽ · 1,2 % · P&amp;L -32,85 ₽ · YTM 15,80 % · D 5,19 · ⚠️ MOEX 17,50 % · закрытие 26.10.2026 · ⚠️ технический дефолт
            • TRUR@ Вечный портфель — 10 шт · 100,00 ₽ · 0,2 % · P&amp;L 0,00 ₽ · вне MOEX
            <b>Структура</b>
            Классы: Деньги 88,3 % · Акции 6,1 % · Облигации 5,4 % · Фонды 0,2 %
            Секторы: Деньги 88,3 % · финансы 6,1 % · госбумаги 5,4 % · не указан 0,2 %
            Эмитенты: Деньги 88,3 % · SBER 6,1 % · RU000A10F397 4,2 % · SU26233RMFS5 1,2 % · TRUR@ 0,2 % · остальные 0,0 %
            Валюты: RUB 100,0 %
            <b>Политика</b> · черновик
            Классы: акции 6,1 % (цель 50 % ± 10) ⚠️ · облигации 5,4 % (цель 30 % ± 10) ⚠️ · фонды 0,2 % (цель 10 % ± 5) ⚠️ · деньги 88,3 % (цель 10 % ± 5) ⚠️
            Факторы: финансовый сектор 9,8 % · чувствительные к ставке 30,5 % · экспортёры 6,0 % · нефтеэкспортёры 2,7 %
            ⚠️ Доля класса «облигации» 5,4 % вне диапазона цели 30 % ± 10
            ⚠️ Проверки рассчитаны по черновику и не означают согласование политики
            Комиссия за 90 дней: 0,040 % от оборота (в политике 0,04 %)
            <b>Доходность</b>
            XIRR с первой операции: -0,8 % годовых
            Период: 28.10.2026 → 30.10.2026
            TWR: +7,35 % · MCFTR -0,53 % · бенчмарк политики -1,10 % (упрощённый)
            По снимкам: просадка сейчас 0,00 %, максимальная -0,98 %
            <b>Доходы и расходы</b>
            С начала года: купоны 30,42 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии -10,00 ₽ · налоги 0,00 ₽
            За всё время: пополнения 50_000,00 ₽ · выводы -1_000,00 ₽ · купоны 30,42 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии -10,00 ₽ · налоги 0,00 ₽ · прочее -5,00 ₽
            ⚠️ Не учтены операции в другой валюте: 1
            Реализованный результат по акциям и фондам (FIFO, без комиссий): +100,00 ₽
            <b>Облигации</b>
            При росте ставок на 1 п.п.: -30,62 ₽
            Ближайшие 14 дней: 06.11 купон RU000A10F397 27,18 ₽
            <b>Деньги</b>
            Упущенный доход по ключевой ставке 14 % (оценка): 497,59 ₽ в месяц, 5_971,07 ₽ в год
            """.trimIndent(),
        )
    }

    @Test
    fun `cash only allocation shows zero for absent classes but missing valuations stay unknown`() {
        val cash = snapshot.copy(totalValue = rub("100"), cash = rub("100"), positions = emptyList())
        val policy = PolicyView(PolicyLoad.Loaded(draftPolicy()), emptyList(), emptyList(), emptyMap(), null, null, emptyList())
        val account = bareAnalysis(cash).copy(
            allocation = ru.enzolu.invest.analytics.portfolio.AllocationCalculator.of(cash, emptyMap(), emptyMap(), emptyMap()),
            policy = policy,
        )
        val html = report.render(listOf(account), stale = false)
        html shouldContain "акции 0,0 % (цель 50 % ± 10)"
        html shouldContain "облигации 0,0 %"
        html shouldContain "фонды 0,0 %"
        html shouldContain "деньги 100,0 %"
        report.render(listOf(account.copy(allocation = null)), stale = false) shouldContain "акции нет данных"
        report.render(listOf(account.copy(policy = policy.copy(unvalued = listOf(sber)))), stale = false) shouldContain
            "акции нет данных"
    }

    @Test
    fun `policy warnings do not expose fallback issuer or position identifiers`() {
        val levels = LimitLevels(pct("20"), pct("30"))
        val deviations = listOf(
            CorporateIssuerBreach("uid:${corp.value}", pct("33"), pct("20")),
            LimitBreach(LimitRef(LimitKey.ISSUER_SHARE), "uid:${corp.value}", pct("33"), levels, BreachLevel.HARD),
            LimitBreach(LimitRef(LimitKey.POSITION_SHARE), sber.value, pct("33"), levels, BreachLevel.HARD),
        )
        val policy = PolicyView(PolicyLoad.Loaded(draftPolicy()), emptyList(), deviations, emptyMap(), null, null, emptyList())
        val html = report.render(listOf(fullAnalysis.copy(policy = policy)), stale = false)
        html shouldNotContain corp.value
        html shouldNotContain sber.value
        html shouldContain "Эмитент (не определён, RU000A10F397):"
        html shouldContain "эмитент (не определён, RU000A10F397):"
        html shouldContain "позиция SBER:"
    }

    @Test
    fun `numeric issuer keys use held profile members and respect the corporate bond scope`() {
        val group = "78901"
        val instruments = known + mapOf(
            corp to known.getValue(corp).copy(name = "Пример <А> & Б"),
            ofz to known.getValue(ofz).copy(sector = "government"),
        )
        val profiles = instruments.mapValues { (_, instrument) ->
            ru.enzolu.invest.analytics.profile.ProfileBuilder.build(instrument.copy(emitterId = group), null, null, null, now)
        }
        val levels = LimitLevels(pct("20"), pct("30"))
        val deviations = listOf(
            CorporateIssuerBreach(group, pct("33"), pct("20")),
            LimitBreach(LimitRef(LimitKey.ISSUER_SHARE), group, pct("33"), levels, BreachLevel.HARD),
            CorporateIssuerBreach("99881", pct("33"), pct("20")),
        )
        val analysis = fullAnalysis.copy(
            sync = fullAnalysis.sync.copy(instruments = instruments), profiles = profiles,
            policy = PolicyView(PolicyLoad.Loaded(draftPolicy()), emptyList(), deviations, emptyMap(), null, null, emptyList()),
        )
        val html = report.render(listOf(analysis), stale = false)
        html shouldContain "Эмитент (выпуск: Пример &lt;А&gt; &amp; Б, RU000A10F397):"
        html shouldContain "эмитент (бумаги: RU000A10F397, SBER):"
        html shouldContain "Эмитент (название недоступно):"
        html shouldNotContain group
        html shouldNotContain "99881"
    }

    @Test
    fun `liquidity warning distinguishes unsupported SPBRU from missing MOEX turnover`() {
        val deviations = listOf(trur, sber).map { IlliquidHeld(it, null, BigDecimal("10000000")) }
        val policy = PolicyView(PolicyLoad.Loaded(draftPolicy()), emptyList(), deviations, emptyMap(), null, null, emptyList())
        val html = report.render(listOf(fullAnalysis.copy(policy = policy)), stale = false)
        html shouldContain "TRUR@: ликвидность неизвестна (нет данных об обороте на SPBRU)"
        html shouldContain "SBER: ликвидность неизвестна (недостаточно данных об обороте)"
    }

    @Test
    fun `DFA with unobserved totals is not reported as empty in portfolio`() {
        val missing = snapshot.copy(positions = emptyList(), totalValue = rub("0"), cash = rub("0"),
            totalValueObserved = false, cashObserved = false)
        val base = bareAnalysis(missing)
        val dfa = account.copy(name = "ЦФА", brokerType = ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA)
        val analysis = base.copy(sync = base.sync.copy(account = dfa))
        val html = report.render(listOf(analysis), stale = false)
        html shouldContain "<b>ЦФА</b> · позиций нет · остатки неизвестны"
        html shouldNotContain "счёт пуст"
    }

    @Test
    fun `portfolio shows registry evidence separately from policy and marks a downgrade`() {
        val row = ru.enzolu.invest.domain.market.IssueRating("Агентство", "A+.ru", date("2026-10-20"), "TBND", "DG")
        val check = ru.enzolu.invest.domain.market.RatingCheck("RU0000000011", now, listOf(row))
        val html = report.render(listOf(fullAnalysis.copy(registryRatings = mapOf(corp to check))), stale = false)
        html shouldContain "RU0000000011 · Агентство · A+.ru · 20.10.2026 · понижение"
        val stale = fullAnalysis.copy(registryRatings = mapOf(corp to check), analyzedAt = now.plusSeconds(172800))
        report.render(listOf(stale), stale = true) shouldContain "проверка 30.10.2026 · данные устарели"
    }

    @Test
    fun `unvalued policy positions show tickers or unknown without internal keys`() {
        val missing = InstrumentUid("missing-uid")
        val policy = PolicyView(
            PolicyLoad.Loaded(draftPolicy()), emptyList(), emptyList(), emptyMap(), null, null, listOf(sber, missing),
        )
        val html = report.render(listOf(fullAnalysis.copy(policy = policy)), stale = false)
        html shouldNotContain missing.value
        html shouldContain "Не учтены в проверках политики: SBER, неизвестный инструмент"
    }

    @Test
    fun `invalid policy and dynamic deviation values are safely rendered`() {
        val invalid = PolicyView(
            load = PolicyLoad.Invalid(listOf("limits.position_share.soft меньше hard <ошибка>")),
            overridesErrors = emptyList(), deviations = emptyList(), factorExposure = emptyMap(),
            commission = null, benchmark = null, unvalued = emptyList(),
        )
        report.render(listOf(fullAnalysis.copy(policy = invalid)), stale = false) shouldContain
            "⚠️ Политика не загружена: limits.position_share.soft меньше hard &lt;ошибка&gt;"

        val loaded = PolicyView(
            load = PolicyLoad.Loaded(draftPolicy(PolicyStatus.APPROVED)),
            overridesErrors = emptyList(),
            deviations = listOf(LimitBreach(
                LimitRef(LimitKey.ISSUER_SHARE), "SBER & <issuer>", pct("31"),
                LimitLevels(pct("20"), pct("30")), BreachLevel.HARD,
            )),
            factorExposure = emptyMap(), commission = null, benchmark = null, unvalued = emptyList(),
        )
        report.render(listOf(fullAnalysis.copy(policy = loaded)), stale = false) shouldContain
            "⚠️ эмитент SBER &amp; &lt;issuer&gt;: 31,0 %, жёсткий лимит"
    }

    @Test
    fun `financial issuers split by exchange id independently of policy tags and ticker`() {
        fun holding(uid: InstrumentUid, id: String?, value: String): Holding {
            val i = known.getValue(uid).copy(emitterId = id, sector = "financial")
            val profile = ru.enzolu.invest.analytics.profile.ProfileBuilder.build(i, null, null, null, now)
            return Holding(uid, i.type, BigDecimal.ONE, BigDecimal(value), profile)
        }
        val holdings = listOf(holding(sber, "3455", "10"), holding(corp, "484", "20"),
            holding(trur, "484", "30"))
        fun render(rows: List<Holding>, missing: Boolean = false): String {
            val view = PolicyView(PolicyLoad.Loaded(draftPolicy()), emptyList(), emptyList(), emptyMap(),
                null, null, if (missing) listOf(ofz) else emptyList(), state = PortfolioState(rows, BigDecimal("40")))
            return report.render(listOf(fullAnalysis.copy(policy = view)), false)
        }
        val text = render(holdings)
        text shouldContain "Банки 20,0 % · RU000A10F397"
        text shouldContain "Биржи 10,0 % · SBER"
        text shouldNotContain "Банки 50,0 %"
        render(holdings, true) shouldNotContain "Банки 20,0 %"
        val unknown = holding(corp, null, "60")
        val overridden = unknown.profile.copy(issuerGroup = unknown.profile.issuerGroup.copy(
            value = "484", source = ru.enzolu.invest.domain.instrument.ProfileSource.OVERRIDE), issuerKnown = true)
        render(listOf(unknown.copy(profile = overridden))) shouldContain "Тип не установлен 60,0 %"
        render(listOf(unknown)) shouldNotContain "uid:"
        render(listOf(holding(sber, "484", "10"), holding(corp, "484", "50"))) shouldContain
            "Банки 60,0 % · RU000A10F397, SBER"
        render(listOf(holding(sber, "9767", "60"))) shouldContain "Страхование 60,0 %"
        render(listOf(holding(sber, "9474", "60"))) shouldContain "Лизинг 60,0 %"
        render(listOf(holding(sber, null, "60"))) shouldContain "Тип не установлен 60,0 % · SBER"
        render(listOf(holding(sber, "10763", "60"))) shouldContain "Холдинги 60,0 % · SBER"
    }

    @Test
    fun `compact portfolio consolidates comparable observed accounts and avoids duplicated positions`() {
        val first = fullAnalysis
        val second = first.copy(sync = first.sync.copy(account = account.copy(id = 2, name = "ИИС <2>"),
            snapshot = snapshot.copy(accountId = 2)))
        fun summary(other: AccountAnalysis) = report.compact(listOf(first, other), false).replace(' ', ' ')
        summary(second) shouldContain "Всего по счетам: 96 614,32 ₽"
        summary(second) shouldContain "ИИС &lt;2&gt;"
        summary(second) shouldNotContain "Флоатер"
        summary(second.copy(sync = second.sync.copy(snapshot = second.sync.snapshot.copy(totalValueObserved = false)))) shouldNotContain "96 614,32"
        summary(second.copy(sync = second.sync.copy(snapshot = second.sync.snapshot.copy(tradingDate = date("2026-10-29"))))) shouldNotContain "96 614,32"
    }

    @Test
    fun `identical deviations only count once per account and upcoming payments stay estimates`() {
        val issue = AllocationBreach(AssetClass.BONDS, pct("5.37"), Band(pct("30"), pct("10")))
        val policy = PolicyView(PolicyLoad.Loaded(draftPolicy()), emptyList(), listOf(issue, issue),
            emptyMap(), null, null, emptyList())
        val input = listOf(fullAnalysis.copy(policy = policy))
        val compact = report.compact(input, false)
        compact shouldContain "Черновик политики · отклонений: 1"
        compact shouldContain "По графику 06.11.2026"
        report.render(input, false).lines().count { "Доля класса" in it } shouldBe 1
    }
}
