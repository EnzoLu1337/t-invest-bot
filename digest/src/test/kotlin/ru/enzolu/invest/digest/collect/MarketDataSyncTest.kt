package ru.enzolu.invest.digest.collect

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.digest.*
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

data class HistoryCall(val board: String, val secid: String, val from: LocalDate, val till: LocalDate)

/** Answers one bar on `till` per history request and records every call. */
class FakeMoex : MoexPort {
    val historyCalls = mutableListOf<HistoryCall>()
    val gCurveCalls = mutableListOf<LocalDate>()
    val scheduleCalls = mutableListOf<String>()
    val infoCalls = mutableListOf<String>()
    var failing = setOf<String>()
    var delayed = emptySet<String>()
    var commodityResponse: List<CommodityFuture> = emptyList()

    override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
        historyCalls += HistoryCall(board, secid, from, till)
        if (secid in failing) throw MarketDataException("MOEX ISS history of $secid failed: 502 Bad Gateway")
        return listOf(DailyBar(secid, board, if (secid in delayed) till.minusDays(1) else till, BigDecimal.ONE, market.unit, null))
    }

    override fun gCurve(date: LocalDate): List<GCurvePoint> {
        gCurveCalls += date
        return listOf(GCurvePoint(date, BigDecimal.ONE, BigDecimal("14")))
    }

    override fun commodityFutures(date: LocalDate): List<CommodityFuture> = commodityResponse

    override fun bondSchedule(secid: String): BondSchedule {
        scheduleCalls += secid
        return BondSchedule(secid, CurrencyCode.RUB, emptyList(), emptyList(), emptyList(), Instant.parse("2026-10-30T16:05:00Z"))
    }

    override fun securityInfo(secid: String): SecurityInfo? {
        infoCalls += secid
        return SecurityInfo(secid, "1", null, null, false, false, Instant.parse("2026-10-30T16:05:00Z"))
    }
}

class FakeCbr : CbrPort {
    val fxCalls = mutableListOf<LocalDate>()
    val keyRateCalls = mutableListOf<Pair<LocalDate, LocalDate>>()
    var failKeyRate = false
    var fxRatesResponse: ((LocalDate) -> List<OfficialFx>)? = null
    var keyRatesResponse: ((LocalDate, LocalDate) -> List<KeyRate>)? = null

    override fun fxRates(date: LocalDate): List<OfficialFx> {
        fxCalls += date
        fxRatesResponse?.let { return it(date) }
        return listOf(OfficialFx(date, CurrencyCode.USD, BigDecimal("80.6761")))
    }

    override fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> {
        keyRateCalls += from to till
        if (failKeyRate) throw MarketDataException("CBR key rate failed: timeout")
        keyRatesResponse?.let { return it(from, till) }
        return listOf(KeyRate(till, BigDecimal("14")))
    }
}

class MarketDataSyncTest {
    // Friday 2026-10-30 19:05 MSK.
    private var now = Instant.parse("2026-10-30T16:05:00Z")
    private val clock = object : Clock() {
        override fun getZone() = ZoneOffset.UTC
        override fun withZone(zone: java.time.ZoneId) = this
        override fun instant() = now
    }
    private val moex = FakeMoex()
    private val cbr = FakeCbr()
    private val store = inMemoryMarketStore()
    private val accounts = InMemoryAccounts()
    private val snapshots = InMemorySnapshots()
    private val instruments = InMemoryInstruments()
    private val sync = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations())

    private fun date(text: String) = LocalDate.parse(text)

    private val ofz = InstrumentUid("ofz-uid")
    private val trur = InstrumentUid("trur-uid")

    private fun instrument(uid: InstrumentUid, ticker: String, classCode: String, type: InstrumentType) = Instrument(
        uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = ticker,
        sector = null, lot = 1, currency = CurrencyCode.RUB,
        nominal = if (type == InstrumentType.BOND) Money.of("1000", CurrencyCode.RUB) else null,
        flags = emptySet(), emitterId = null, updatedAt = now,
    )

    @Test
    fun `only completed TQBR sessions enrich the stored bar and preserve turnover`() {
        hold()
        var calls = 0
        val day = date("2026-10-30")
        val main = ru.enzolu.invest.domain.market.SessionPrices(BigDecimal("0.8"), BigDecimal("1.2"), BigDecimal.ONE)
        val feed = object : MoexPort by moex {
            override fun mainSession(secid: String, date: LocalDate): ru.enzolu.invest.domain.market.SessionPrices {
                calls++
                secid shouldBe "SBER"
                date shouldBe day
                return main
            }
        }
        val collector = MarketDataSync(feed, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations())
        now = now.minusSeconds(3600)
        collector.sync()
        calls shouldBe 0
        now = now.plusSeconds(3600)
        collector.sync()
        calls shouldBe 1
        val saved = store.bars.findRange("SBER", "TQBR", day, day).single()
        saved.main shouldBe main
        saved.tradedValue shouldBe null
        store.bars.saveAll(listOf(saved.copy(main = null)))
        collector.syncInstrument(sberInstrument(now))
        store.bars.findRange("SBER", "TQBR", day, day).single().main shouldBe main
    }

    @Test
    fun `sold out conditional recommendation repairs only missing sessions within its validity`() {
        val day = date("2026-10-29")
        val prices = ru.enzolu.invest.domain.market.SessionPrices(BigDecimal("0.8"), BigDecimal("1.2"), BigDecimal.ONE)
        val reads = mutableListOf<LocalDate>()
        val feed = object : MoexPort by moex {
            override fun mainSession(secid: String, date: LocalDate): ru.enzolu.invest.domain.market.SessionPrices {
                secid shouldBe "SBER"
                reads += date
                return prices
            }
        }
        val terms = TradeTerms(4, 1, "A1", 1, 1, 1, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN,
            BigDecimal.ONE, now.minusSeconds(172800), "MCFTR", BigDecimal.TEN,
            ru.enzolu.invest.domain.policy.Confidence.HIGH, true, false, PriceLevels(BigDecimal.ONE, BigDecimal.TEN))
        val draft = RecommendationDraft(SBER, "SBER", Advice.SELL, InvestmentThesis(Stance.NEGATIVE, "Риск", null, 60),
            day, listOf("F1"), "Лимит", "Рост", "Неизвестно", trade = terms)
        val history = object : ru.enzolu.invest.domain.port.RecommendationHistory {
            // The combined view can be displaced by a later REVIEW for the same instrument.
            override fun officialUnsettled(through: LocalDate) = listOf(Recommendation(draft, 1, 1, null, 1, day, terms.referenceAt))
            override fun latest(uids: Set<InstrumentUid>, through: LocalDate) = emptyList<Recommendation>()
        }
        val collector = MarketDataSync(feed, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations(), history)
        collector.sync()
        collector.sync()
        reads shouldBe listOf(day)
        store.bars.findRange("SBER", "TQBR", day, day).single().main shouldBe prices
    }

    private fun hold() {
        val accountId = accounts.upsert(Account(null, "2000123456", AccountKind.REAL, "Брокерский счёт", true)).id!!
        instruments.upsert(sberInstrument(now))
        instruments.upsert(instrument(ofz, "SU26233RMFS5", "TQOB", InstrumentType.BOND))
        instruments.upsert(instrument(trur, "TRUR@", "SPBRU", InstrumentType.ETF))
        fun position(uid: InstrumentUid) = Position(uid, BigDecimal.ONE, rub("100"), rub("100"), rub("100"), null, null)
        snapshots.save(
            PortfolioSnapshot(
                accountId, date("2026-10-30"), now, rub("400"), rub("100"),
                listOf(position(SBER), position(ofz), position(trur)),
            ),
        )
    }

    @Test
    fun `closed securities use executed sales and stored sessions without refreshing references or replacing bars`() {
        hold()
        val sold = InstrumentUid("sold")
        val cancelled = InstrumentUid("cancelled")
        instruments.upsert(instrument(sold, "OLD", "TQBR", InstrumentType.SHARE))
        instruments.upsert(instrument(cancelled, "VOID", "TQBR", InstrumentType.SHARE))
        val ledger = InMemoryOperations()
        val sale = Operation("sale", 1, null, now.minusSeconds(86400), OperationType.SELL, "OPERATION_TYPE_SELL",
            OperationState.EXECUTED, sold, BigDecimal.ONE, null, rub("100"))
        ledger.saveAll(listOf(sale, sale.copy(brokerOpId = "void", state = OperationState.CANCELED, instrumentUid = cancelled),
            sale.copy(brokerOpId = "held", instrumentUid = SBER), sale.copy(brokerOpId = "unsupported", instrumentUid = trur)))
        val day = date("2026-10-27")
        store.bars.saveAll(listOf(day, day.plusDays(1)).map {
            DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null)
        } + DailyBar("OLD", "TQBR", day, BigDecimal.TEN, MoexMarket.SHARES.unit, null))
        val source = object : MoexPort by moex {
            override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
                val bars = moex.history(market, board, secid, from, till)
                return if (secid == "OLD") listOf(day, day.plusDays(1), till).map { bars.single().copy(date = it) } else bars
            }
        }
        val collector = MarketDataSync(source, cbr, store, accounts, snapshots, instruments, clock, ledger)
        collector.sync().savedBars shouldBe 16
        moex.historyCalls.map { it.secid } shouldNotContain "VOID"
        moex.historyCalls.map { it.secid } shouldNotContain "TRUR@"
        moex.historyCalls.count { it.secid == "SBER" } shouldBe 1
        moex.infoCalls shouldNotContain "OLD"
        store.bars.findRange("OLD", "TQBR", day, day.plusDays(3)).map { it.close } shouldBe listOf(BigDecimal.TEN, BigDecimal.ONE)
        collector.sync()
        moex.historyCalls.count { it.secid == "OLD" } shouldBe 1
    }

    @Test
    fun `first sync backfills indices and held MOEX instruments`() {
        hold()

        val report = sync.sync()

        report.warnings shouldBe emptyList()
        report.savedBars shouldBe 15
        moex.historyCalls.map { it.secid } shouldContainExactlyInAnyOrder
            MarketDataSync.INDICES.map { it.secid } + listOf(MarketDataSync.CNY_RUB.secid, "SBER", "SU26233RMFS5")
        moex.historyCalls shouldContain HistoryCall("TQBR", "SBER", date("2025-09-25"), date("2026-10-30"))
        moex.historyCalls shouldContain HistoryCall("RTSI", "MCFTR", date("2025-09-25"), date("2026-10-30"))
        moex.historyCalls.map { it.secid } shouldNotContain "TRUR@"
        moex.scheduleCalls shouldContainExactly listOf("SU26233RMFS5")
        moex.infoCalls shouldContainExactlyInAnyOrder listOf("SBER", "SU26233RMFS5")
        moex.gCurveCalls shouldContainExactly listOf(
            date("2026-10-20"), date("2026-10-21"), date("2026-10-22"), date("2026-10-23"),
            date("2026-10-26"), date("2026-10-27"), date("2026-10-28"), date("2026-10-29"), date("2026-10-30"),
        )
        cbr.fxCalls shouldBe (0L..10L).map { date("2026-10-20").plusDays(it) }
        cbr.keyRateCalls shouldContainExactly listOf(date("2025-09-25") to date("2026-10-30"))
        store.bars.findRange("SBER", "TQBR", date("2026-10-30"), date("2026-10-30")).size shouldBe 1
    }

    @Test
    fun `sync stores only commodity observations not later than today`() {
        val source = FakeMoex().apply {
            commodityResponse = listOf(
                CommodityFuture(CommodityFutureKind.BRENT, "BRF7", date("2027-01-04"), date("2026-10-30"), BigDecimal("90.9"), BigDecimal("90.6")),
                CommodityFuture(CommodityFutureKind.GOLD, "GDH7", date("2027-03-19"), date("2026-10-31"), BigDecimal("3750.1"), BigDecimal("3741.3")),
            )
        }
        val commodities = InMemoryCommodityFutures()
        val collector = MarketDataSync(source, cbr, inMemoryMarketStore(commodities = commodities), accounts, snapshots, instruments, clock, InMemoryOperations())

        collector.sync()

        commodities.latest() shouldContainExactly listOf(
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", date("2027-01-04"), date("2026-10-30"), BigDecimal("90.9"), BigDecimal("90.6")),
        )
    }

    @Test
    fun `year opening is repaired first for sold securities even when newer months are missing`() {
        hold()
        val sold = InstrumentUid("sold")
        instruments.upsert(instrument(sold, "OLD", "TQBR", InstrumentType.SHARE))
        val ledger = InMemoryOperations()
        ledger.saveAll(listOf(Operation("sale", 1, null, now.minusSeconds(86400), OperationType.SELL,
            "OPERATION_TYPE_SELL", OperationState.EXECUTED, sold, BigDecimal.ONE, null, rub("100"))))
        val opening = date("2025-12-30")
        store.bars.saveAll((listOf(opening) + (1L..5L).map { opening.plusMonths(it) }).map {
            DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null)
        })
        val collector = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock, ledger)
        collector.sync()
        val calls = moex.historyCalls.filter { it.secid == "OLD" }
        calls.size shouldBe 3
        calls.first() shouldBe HistoryCall("TQBR", "OLD", date("2025-12-01"), date("2025-12-31"))
        moex.historyCalls.clear()
        collector.sync()
        moex.historyCalls.filter { it.secid == "OLD" }.none { it in calls } shouldBe true
    }

    @Test
    fun `incremental sync fills only missing IMOEX sessions inside stored security history`() {
        hold()
        val first = date("2026-10-23")
        val missing = date("2026-10-27")
        val latest = date("2026-10-29")
        store.bars.saveAll(listOf(first.minusDays(1), first, missing, latest).map {
            DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null)
        })
        store.bars.saveAll(listOf(first, latest).map {
            DailyBar("SBER", "TQBR", it, BigDecimal.TEN, MoexMarket.SHARES.unit, null)
        })
        val report = sync.sync()
        moex.historyCalls.filter { it.secid == "SBER" } shouldContainExactly listOf(
            HistoryCall("TQBR", "SBER", latest, date("2026-10-30")),
            HistoryCall("TQBR", "SBER", missing, missing),
            HistoryCall("TQBR", "SBER", first.minusDays(1), first.minusDays(1)))
        store.bars.findRange("SBER", "TQBR", missing, missing).single().date shouldBe missing
        report.savedBars shouldBe 17
        moex.historyCalls.clear()
        sync.sync()
        moex.historyCalls.filter { it.secid == "SBER" }.size shouldBe 1
    }

    @Test
    fun `incremental sync repairs a session before the first stored security bar`() {
        hold()
        val openingGap = date("2026-10-22")
        val first = date("2026-10-23")
        val latest = date("2026-10-29")
        store.bars.saveAll(listOf(openingGap, first, latest).map {
            DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null)
        })
        store.bars.saveAll(listOf(first, latest).map {
            DailyBar("SBER", "TQBR", it, BigDecimal.TEN, MoexMarket.SHARES.unit, null)
        })

        sync.sync()

        moex.historyCalls.filter { it.secid == "SBER" } shouldContain
            HistoryCall("TQBR", "SBER", openingGap, openingGap)
        store.bars.findRange("SBER", "TQBR", openingGap, openingGap).single().date shouldBe openingGap
    }

    @Test
    fun `duplicate history rows are rejected instead of choosing an arbitrary close`() {
        hold()
        val source = object : MoexPort by moex {
            override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
                if (secid == "SBER") {
                    return listOf(
                        DailyBar(secid, board, till, BigDecimal("10"), market.unit, null),
                        DailyBar(secid, board, till, BigDecimal("11"), market.unit, null),
                    )
                }
                return moex.history(market, board, secid, from, till)
            }
        }

        val report = MarketDataSync(source, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations()).sync()

        report.warnings shouldContain "MOEX ISS history returned duplicate SBER/TQBR row for 2026-10-30"
        store.bars.findRange("SBER", "TQBR", date("2026-10-30"), date("2026-10-30")) shouldBe emptyList()
    }

    @Test
    fun `unpublished and failed closes cannot block other dates or create synthetic bars`() {
        hold()
        val first = date("2026-10-19")
        val latest = date("2026-10-26")
        val days = (1L..4L).map { first.plusDays(it) }
        store.bars.saveAll(days.map { DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null) })
        store.bars.saveAll(listOf(first, latest).map {
            DailyBar("SBER", "TQBR", it, BigDecimal.TEN, MoexMarket.SHARES.unit, null)
        })
        val attempts = mutableListOf<LocalDate>()
        val partial = object : MoexPort by moex {
            override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
                if (secid == "SBER" && till in days) {
                    attempts += till
                    when (till) {
                        days[3] -> throw MarketDataException("Unavailable")
                        days[2] -> return emptyList()
                        days[1] -> return moex.history(market, "TQTF", secid, from, till)
                    }
                }
                return moex.history(market, board, secid, from, till)
            }
        }
        val collector = MarketDataSync(partial, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations())
        collector.sync().warnings shouldContain "Unavailable"
        attempts shouldContainExactly days.reversed().take(3)
        collector.sync()
        attempts[3] shouldBe days.first()
        store.bars.findRange("SBER", "TQBR", days.first(), days.last()).map { it.date } shouldBe listOf(days.first())
        store.bars.findRange("SBER", "TQTF", days.first(), days.last()) shouldBe emptyList()
    }

    @Test
    fun `next sync is incremental and keeps fresh reference data`() {
        hold()
        sync.sync()
        moex.historyCalls.clear(); moex.gCurveCalls.clear(); moex.scheduleCalls.clear(); moex.infoCalls.clear()
        cbr.fxCalls.clear(); cbr.keyRateCalls.clear()
        now = Instant.parse("2026-11-02T16:05:00Z") // Monday

        sync.sync()

        moex.historyCalls shouldContain HistoryCall("TQBR", "SBER", date("2026-10-30"), date("2026-11-02"))
        moex.gCurveCalls shouldContainExactly listOf(date("2026-10-30"), date("2026-11-02"))
        cbr.fxCalls shouldContainExactly listOf(date("2026-10-30"), date("2026-10-31"), date("2026-11-01"), date("2026-11-02"))
        cbr.keyRateCalls shouldContainExactly listOf(date("2026-10-30") to date("2026-11-02"))
        moex.scheduleCalls shouldBe emptyList()
        moex.infoCalls shouldBe emptyList()
    }

    @Test
    fun `reference data older than seven days is refreshed`() {
        hold()
        sync.sync()
        moex.scheduleCalls.clear(); moex.infoCalls.clear()
        now = Instant.parse("2026-11-06T16:05:01Z")

        sync.sync()

        moex.scheduleCalls shouldContainExactly listOf("SU26233RMFS5")
        moex.infoCalls shouldContainExactlyInAnyOrder listOf("SBER", "SU26233RMFS5")
    }

    @Test
    fun `a failing source becomes a warning and the rest still syncs`() {
        hold()
        moex.failing = setOf("IMOEX")
        cbr.failKeyRate = true

        val report = sync.sync()

        report.warnings shouldContainExactly listOf(
            "MOEX ISS history of IMOEX failed: 502 Bad Gateway",
            "CBR key rate failed: timeout",
        )
        store.bars.latestDate("SBER", "TQBR") shouldBe date("2026-10-30")
        store.fxRates.latestDate() shouldBe date("2026-10-30")
    }

    @Test
    fun `duplicate CBR official rows are rejected instead of choosing an arbitrary rate`() {
        cbr.fxRatesResponse = { day ->
            listOf(
                OfficialFx(day, CurrencyCode.USD, BigDecimal("80")),
                OfficialFx(day, CurrencyCode.USD, BigDecimal("81")),
            )
        }

        val report = sync.sync()

        report.warnings shouldContain "CBR official rates returned duplicate USD for 2026-10-20"
        store.fxRates.findRange(date("2026-10-20"), date("2026-10-30")) shouldBe emptyList()
    }

    @Test
    fun `duplicate CBR key-rate dates are rejected instead of choosing an arbitrary rate`() {
        cbr.keyRatesResponse = { _, till ->
            listOf(
                KeyRate(till, BigDecimal("14")),
                KeyRate(till, BigDecimal("15")),
            )
        }

        val report = sync.sync()

        report.warnings shouldContain "CBR key rates returned duplicate date 2026-10-30"
        store.keyRates.findRange(date("2025-09-25"), date("2026-10-30")) shouldBe emptyList()
    }

    @Test
    fun `without snapshots only indices and macro data sync`() {
        sync.sync()

        moex.historyCalls.map { it.secid } shouldContainExactlyInAnyOrder
            (MarketDataSync.INDICES.map { it.secid } + MarketDataSync.CNY_RUB.secid)
        moex.scheduleCalls shouldBe emptyList()
    }

    @Test
    fun `series of an instrument follows its MOEX board`() {
        MarketDataSync.seriesOf(sberInstrument(now)) shouldBe MarketSeries(MoexMarket.SHARES, "TQBR", "SBER")
        MarketDataSync.seriesOf(instrument(trur, "TRUR@", "SPBRU", InstrumentType.ETF)) shouldBe null
    }

    @Test
    fun `stale G-curve and official rates restart ten days back`() {
        store.gCurve.saveAll(listOf(GCurvePoint(date("2026-09-01"), BigDecimal.ONE, BigDecimal("14"))))
        store.fxRates.saveAll(listOf(OfficialFx(date("2026-09-01"), CurrencyCode.USD, BigDecimal("80"))))

        sync.sync()

        moex.gCurveCalls.first() shouldBe date("2026-10-20")
        cbr.fxCalls.first() shouldBe date("2026-10-20")
    }

    @Test
    fun `a fresh curve does not hide missing IMOEX sessions and a failed date is retried`() {
        val first = date("2026-10-01")
        val missing = date("2026-10-02")
        val recentGap = date("2026-10-27")
        val latest = date("2026-10-29")
        val today = date("2026-10-30")
        store.gCurve.saveAll(listOf(first, latest).map { GCurvePoint(it, BigDecimal.ONE, BigDecimal("14")) })
        store.bars.saveAll(listOf(first.minusDays(1), first, missing, date("2026-10-03"), recentGap, latest).map {
            DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null)
        })
        val flaky = object : MoexPort by moex {
            override fun gCurve(date: LocalDate): List<GCurvePoint> {
                if (date == missing) throw MarketDataException("curve unavailable")
                return moex.gCurve(date)
            }
        }

        val report = MarketDataSync(flaky, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations()).sync()

        report.warnings shouldContainExactly listOf("curve unavailable")
        moex.gCurveCalls shouldContainExactlyInAnyOrder listOf(latest, today, recentGap)
        store.gCurve.findOn(missing) shouldBe emptyList()
        moex.gCurveCalls.clear()
        sync.sync()
        moex.gCurveCalls shouldContainExactlyInAnyOrder listOf(today, missing)
        store.gCurve.findOn(missing).single().date shouldBe missing
        moex.gCurveCalls.clear()
        sync.sync()
        moex.gCurveCalls shouldContainExactly listOf(today)
    }

    @Test
    fun `long downtime refreshes recent curves first and recovers older sessions in bounded batches`() {
        val first = date("2026-09-01")
        store.gCurve.saveAll(listOf(GCurvePoint(first, BigDecimal.ONE, BigDecimal("14"))))
        val older = (1L..28L).map { first.plusDays(it) }.filter { it.dayOfWeek.value <= 5 }
        store.bars.saveAll(older.map { DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null) })

        sync.sync()

        moex.gCurveCalls.first() shouldBe date("2026-10-20")
        moex.gCurveCalls.filter { it in older }.size shouldBe 10
        moex.gCurveCalls.clear()
        sync.sync()
        moex.gCurveCalls.filter { it in older }.size shouldBe 10
        older.all { store.gCurve.findOn(it).isNotEmpty() } shouldBe true
    }

    @Test
    fun `empty publications cannot starve later gaps or be stored as zero yields`() {
        val first = date("2026-09-01")
        val latest = date("2026-10-30")
        store.gCurve.saveAll(listOf(first, latest).map { GCurvePoint(it, BigDecimal.ONE, BigDecimal("14")) })
        val sessions = (1L..16L).map { first.plusDays(it) }.filter { it.dayOfWeek.value <= 5 }
        store.bars.saveAll(sessions.map { DailyBar("IMOEX", "SNDX", it, BigDecimal.ONE, MoexMarket.INDEX.unit, null) })
        val sparse = object : MoexPort by moex {
            override fun gCurve(date: LocalDate): List<GCurvePoint> =
                if (date in sessions.take(10)) emptyList() else moex.gCurve(date)
        }
        val collector = MarketDataSync(sparse, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations())

        collector.sync()
        collector.sync()

        sessions.take(10).all { store.gCurve.findOn(it).isEmpty() } shouldBe true
        sessions.drop(10).all { store.gCurve.findOn(it).isNotEmpty() } shouldBe true
    }

    @Test
    fun `a security MOEX does not describe becomes a warning`() {
        hold()
        val undescribedSber = object : MoexPort by moex {
            override fun securityInfo(secid: String): SecurityInfo? =
                if (secid == "SBER") null else moex.securityInfo(secid)
        }

        val report = MarketDataSync(undescribedSber, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations()).sync()

        report.warnings shouldContainExactly listOf("MOEX ISS has no description of SBER")
        store.securityInfo.findBySecids(listOf("SBER", "SU26233RMFS5")).map { it.secid } shouldContainExactly
            listOf("SU26233RMFS5")
    }

    @Test
    fun `a repository failure is not turned into a warning`() {
        val failingBars = object : MarketBarRepository by store.bars {
            override fun saveAll(bars: List<DailyBar>) {
                throw IllegalStateException("market_bar is unavailable")
            }
        }
        val failing = MarketDataSync(moex, cbr, store.copy(bars = failingBars), accounts, snapshots, instruments, clock, InMemoryOperations())

        shouldThrow<IllegalStateException> { failing.sync() }.message shouldBe "market_bar is unavailable"
    }

    @Test
    fun `instrument outside supported MOEX boards triggers no requests`() {
        val unsupported = instrument(SBER, "TEST", "UNSUPPORTED", InstrumentType.SHARE)
        sync.syncInstrument(unsupported) shouldBe MarketSyncReport(0, emptyList())
        moex.historyCalls shouldBe emptyList()
        moex.infoCalls shouldBe emptyList()
        moex.scheduleCalls shouldBe emptyList()
    }

    @Test
    fun `syncs one instrument bars and reference data`() {
        val held = instrument(SBER, "SBER", "TQBR", InstrumentType.SHARE)
        val report = sync.syncInstrument(held)

        report.warnings shouldBe emptyList()
        moex.historyCalls shouldContain HistoryCall("TQBR", "SBER", date("2025-09-25"), date("2026-10-30"))
        moex.infoCalls shouldContain "SBER"
        report.savedBars shouldBe 1
    }

    @Test
    fun `regular series sync keeps only bars matching requested series and range`() {
        val held = instrument(SBER, "SBER", "TQBR", InstrumentType.SHARE)
        val source = object : MoexPort by moex {
            override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> =
                listOf(
                    DailyBar(secid, board, till, BigDecimal.ONE, market.unit, null),
                    DailyBar("OTHER", board, till, BigDecimal.ONE, market.unit, null),
                    DailyBar(secid, "TQTF", till, BigDecimal.ONE, market.unit, null),
                    DailyBar(secid, board, from.minusDays(1), BigDecimal.ONE, market.unit, null),
                    DailyBar(secid, board, till.plusDays(1), BigDecimal.ONE, market.unit, null),
                    DailyBar(secid, board, till, BigDecimal.ONE, QuoteUnit.POINTS, null),
                )
        }

        val collector = MarketDataSync(source, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations())
        val report = collector.syncInstrument(held)

        report.savedBars shouldBe 1
        store.bars.findRange("SBER", "TQBR", date("2026-10-30"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar("SBER", "TQBR", date("2026-10-30"), BigDecimal.ONE, QuoteUnit.CURRENCY, null),
        )
        store.bars.findRange("OTHER", "TQBR", date("2025-01-01"), date("2027-01-01")) shouldBe emptyList()
        store.bars.findRange("SBER", "TQTF", date("2025-01-01"), date("2027-01-01")) shouldBe emptyList()
    }

    @Test
    fun `instrument sync rejects reference data for another security`() {
        val held = instrument(ofz, "SU26233RMFS5", "TQOB", InstrumentType.BOND)
        val source = object : MoexPort by moex {
            override fun securityInfo(secid: String): SecurityInfo =
                SecurityInfo("OTHER", "1", null, null, false, false, Instant.parse("2026-10-30T16:05:00Z"))

            override fun bondSchedule(secid: String): BondSchedule =
                BondSchedule("OTHER", CurrencyCode.RUB, emptyList(), emptyList(), emptyList(), Instant.parse("2026-10-30T16:05:00Z"))
        }

        val collector = MarketDataSync(source, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations())
        val report = collector.syncInstrument(held)

        report.warnings shouldContainExactly listOf(
            "MOEX ISS security info returned OTHER for SU26233RMFS5",
            "MOEX ISS bond schedule returned OTHER for SU26233RMFS5",
        )
        store.securityInfo.findBySecids(listOf("OTHER")) shouldBe emptyList()
        store.bondSchedules.findBySecids(listOf("OTHER")) shouldBe emptyList()
    }

    @Test
    fun `G-curve sync keeps only points for requested session`() {
        val wrongDate = date("2020-01-01")
        val source = object : MoexPort by moex {
            override fun gCurve(date: LocalDate): List<GCurvePoint> =
                listOf(GCurvePoint(wrongDate, BigDecimal.ONE, BigDecimal("14")))
        }

        MarketDataSync(source, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations()).sync()

        store.gCurve.findOn(wrongDate) shouldBe emptyList()
    }

    @Test
    fun `duplicate G-curve tenors are rejected instead of choosing an arbitrary yield`() {
        val source = object : MoexPort by moex {
            override fun gCurve(date: LocalDate): List<GCurvePoint> {
                if (date == LocalDate.parse("2026-10-30")) {
                    return listOf(
                        GCurvePoint(date, BigDecimal.ONE, BigDecimal("14")),
                        GCurvePoint(date, BigDecimal.ONE, BigDecimal("15")),
                    )
                }
                return moex.gCurve(date)
            }
        }

        val report = MarketDataSync(source, cbr, store, accounts, snapshots, instruments, clock, InMemoryOperations()).sync()

        report.warnings shouldContain "MOEX ISS G-curve returned duplicate tenor 1 for 2026-10-30"
        store.gCurve.findOn(date("2026-10-30")) shouldBe emptyList()
    }

    @Test
    fun `recent curves include working Saturday and skip additional sessions`() {
        val fixed = java.time.Clock.fixed(Instant.parse("2027-02-24T16:05:00Z"), java.time.ZoneOffset.UTC)
        MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, fixed, InMemoryOperations()).sync()
        (date("2027-02-20") in moex.gCurveCalls) shouldBe true
        (date("2027-02-23") in moex.gCurveCalls) shouldBe false
    }
    @Test
    fun `successful requests can miss closes and a later inclusive refresh repairs them`() {
        moex.delayed = setOf("MCFTR", "RGBITR")
        val first = sync.sync()
        (first.savedBars > 0) shouldBe true
        for (code in moex.delayed) {
            first.warnings.any { code in it && "30.10.2026" in it && "29.10.2026" in it } shouldBe true
        }
        moex.delayed = emptySet()
        sync.sync().warnings.none { "MCFTR" in it || "RGBITR" in it } shouldBe true
        moex.historyCalls.last { it.secid == "MCFTR" }.from shouldBe date("2026-10-29")
    }
}
