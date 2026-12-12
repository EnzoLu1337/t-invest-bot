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
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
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

    override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> {
        historyCalls += HistoryCall(board, secid, from, till)
        if (secid in failing) throw MarketDataException("MOEX ISS history of $secid failed: 502 Bad Gateway")
        return listOf(DailyBar(secid, board, till, BigDecimal.ONE, market.unit, null))
    }

    override fun gCurve(date: LocalDate): List<GCurvePoint> {
        gCurveCalls += date
        return listOf(GCurvePoint(date, BigDecimal.ONE, BigDecimal("14")))
    }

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

    override fun fxRates(date: LocalDate): List<OfficialFx> {
        fxCalls += date
        return listOf(OfficialFx(date, CurrencyCode.USD, BigDecimal("80.6761")))
    }

    override fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> {
        keyRateCalls += from to till
        if (failKeyRate) throw MarketDataException("CBR key rate failed: timeout")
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
    private val sync = MarketDataSync(moex, cbr, store, accounts, snapshots, instruments, clock)

    private fun date(text: String) = LocalDate.parse(text)

    private val ofz = InstrumentUid("ofz-uid")
    private val trur = InstrumentUid("trur-uid")

    private fun instrument(uid: InstrumentUid, ticker: String, classCode: String, type: InstrumentType) = Instrument(
        uid = uid, figi = "figi-$ticker", ticker = ticker, classCode = classCode, isin = null, type = type, name = ticker,
        sector = null, lot = 1, currency = CurrencyCode.RUB,
        nominal = if (type == InstrumentType.BOND) Money.of("1000", CurrencyCode.RUB) else null,
        flags = emptySet(), emitterId = null, updatedAt = now,
    )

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
    fun `first sync backfills indices and held MOEX instruments`() {
        hold()

        val report = sync.sync()

        report.warnings shouldBe emptyList()
        report.savedBars shouldBe 14
        moex.historyCalls.map { it.secid } shouldContainExactlyInAnyOrder
            MarketDataSync.INDICES.map { it.secid } + listOf("SBER", "SU26233RMFS5")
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
    fun `without snapshots only indices and macro data sync`() {
        sync.sync()

        moex.historyCalls.map { it.secid } shouldContainExactlyInAnyOrder MarketDataSync.INDICES.map { it.secid }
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

        val report = MarketDataSync(flaky, cbr, store, accounts, snapshots, instruments, clock).sync()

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
        val collector = MarketDataSync(sparse, cbr, store, accounts, snapshots, instruments, clock)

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

        val report = MarketDataSync(undescribedSber, cbr, store, accounts, snapshots, instruments, clock).sync()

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
        val failing = MarketDataSync(moex, cbr, store.copy(bars = failingBars), accounts, snapshots, instruments, clock)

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
}
