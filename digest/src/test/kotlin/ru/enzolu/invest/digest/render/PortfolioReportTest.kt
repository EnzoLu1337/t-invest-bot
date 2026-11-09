package ru.enzolu.invest.digest.render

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
            TWR с 28.10.2026: +7,3 % · MCFTR -0,5 % · просадка от пика: макс. -1,0 %, сейчас 0,0 %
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
            TWR: нет данных (нужно два снимка или больше)
            <b>Доходы и расходы</b>
            С начала года: купоны 0,00 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии 0,00 ₽ · налоги 0,00 ₽
            За всё время: пополнения 0,00 ₽ · выводы 0,00 ₽ · купоны 0,00 ₽ · дивиденды 0,00 ₽ · погашения 0,00 ₽ · комиссии 0,00 ₽ · налоги 0,00 ₽
            Реализованный результат по акциям и фондам (FIFO, без комиссий): 0,00 ₽ · ⚠️ неполные данные о сделках: gazp-uid
            <b>Деньги</b>
            Упущенный доход по ключевой ставке: нет данных
            """.trimIndent(),
        )
    }

    @Test
    fun `an empty account is one line without sections`() {
        val empty = PortfolioSnapshot(1, date("2026-10-30"), now, rub("0"), rub("0"), emptyList())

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
        text shouldContain "\nTWR с 28.10.2026: +7,3 % · MCFTR нет данных · просадка от пика: макс. -1,0 %, сейчас 0,0 %\n"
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
}
