package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository
import ru.enzolu.invest.domain.time.moscowDate

/** The market data repositories, grouped because collect and analysis use them together. */
data class MarketStore(
    val bars: MarketBarRepository,
    val keyRates: KeyRateRepository,
    val fxRates: FxRateRepository,
    val gCurve: GCurveRepository,
    val securityInfo: SecurityInfoRepository,
    val bondSchedules: BondScheduleRepository,
)

/** A MOEX series the bot keeps daily bars for. */
data class MarketSeries(val market: MoexMarket, val board: String, val secid: String)

/** Outcome of one sync; every failed request is one warning. */
data class MarketSyncReport(val savedBars: Int, val warnings: List<String>)

/**
 * Spec §8.1 for market and macro data: MOEX ISS history, G-curve, bond reference data; CBR rates.
 * A [MarketDataException] of one request becomes a warning and the other requests still run (§17); repository
 * failures propagate. Syncs are serialized: the startup sync and the scheduled job may overlap.
 */
class MarketDataSync(
    private val moex: MoexPort,
    private val cbr: CbrPort,
    private val store: MarketStore,
    private val accounts: AccountRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val instruments: InstrumentRepository,
    private val clock: Clock,
) {
    private val lock = ReentrantLock()
    private var lastCurveGapAttempt: LocalDate? = null // Guarded by lock; only the scan order depends on it.

    fun sync(): MarketSyncReport = lock.withLock {
        val now = clock.instant()
        val today = now.moscowDate()
        val warnings = mutableListOf<String>()

        val heldSeries = heldInstruments().mapNotNull { instrument -> seriesOf(instrument)?.let { instrument to it } }
        var savedBars = 0
        (INDICES + heldSeries.map { (_, series) -> series }).distinct().forEach { series ->
            attempt(warnings) { savedBars += syncBars(series, today) }
        }

        val staleBefore = now.minus(REFERENCE_MAX_AGE)
        val bondSecids = heldSeries.filter { (instrument, series) ->
            instrument.type == InstrumentType.BOND && series.market == MoexMarket.BONDS
        }.map { (_, series) -> series.secid }.toSet()
        val freshSchedules = store.bondSchedules.findBySecids(bondSecids)
            .filter { it.fetchedAt > staleBefore }.map { it.secid }.toSet()
        (bondSecids - freshSchedules).forEach { secid -> attempt(warnings) { store.bondSchedules.upsert(moex.bondSchedule(secid)) } }

        val infoSecids = heldSeries.map { (_, series) -> series.secid }.toSet()
        val freshInfos = store.securityInfo.findBySecids(infoSecids)
            .filter { it.fetchedAt > staleBefore }.map { it.secid }.toSet()
        (infoSecids - freshInfos).forEach { secid ->
            attempt(warnings) {
                val info = moex.securityInfo(secid) ?: throw MarketDataException("MOEX ISS has no description of $secid")
                store.securityInfo.upsert(info)
            }
        }

        val curveDates = store.gCurve.latestDates(BACKFILL_DAYS.toInt() + 1).filter { it <= today }.toSet()
        val recent = daysFrom(curveDates.maxOrNull(), today, RECENT_DAYS)
        recent.filter(::isWeekday).forEach { day -> attempt(warnings) { store.gCurve.saveAll(moex.gCurve(day)) } }
        daysFrom(store.fxRates.latestDate(), today, RECENT_DAYS)
            .forEach { day -> attempt(warnings) { store.fxRates.saveAll(cbr.fxRates(day)) } }
        attempt(warnings) {
            val from = store.keyRates.latestDate() ?: today.minusDays(BACKFILL_DAYS)
            store.keyRates.saveAll(cbr.keyRates(from, today))
        }

        // Repair history only after current market and CBR data have been collected.
        repairCurveGaps(today, recent.first(), curveDates, warnings)
        log.info("Market data synced: {} bars, {} warnings", savedBars, warnings.size)
        MarketSyncReport(savedBars, warnings)
    }

    /** Use actual IMOEX sessions, not calendar days. Never extend history before the first stored curve. */
    private fun repairCurveGaps(
        today: LocalDate,
        recentFrom: LocalDate,
        stored: Set<LocalDate>,
        warnings: MutableList<String>,
    ) {
        val first = stored.minOrNull() ?: return
        val from = maxOf(first.plusDays(1), today.minusDays(BACKFILL_DAYS))
        if (from >= recentFrom) return
        val gaps = store.bars.findRange("IMOEX", "SNDX", from, recentFrom.minusDays(1))
            .map { it.date }
            .filter { isWeekday(it) && it !in stored }
        // Rotate past failed or unpublished curves so they cannot block other gaps on later runs.
        val cursor = lastCurveGapAttempt
        val (later, earlier) = gaps.partition { cursor == null || it > cursor }
        (later + earlier).take(CURVE_REPAIR_BATCH).forEach { day ->
            attempt(warnings) { store.gCurve.saveAll(moex.gCurve(day)) }
            lastCurveGapAttempt = day
        }
    }

    private fun isWeekday(date: LocalDate) = date.dayOfWeek != DayOfWeek.SATURDAY && date.dayOfWeek != DayOfWeek.SUNDAY

    /** Bars from the latest stored date (re-fetched: a corrected close replaces the stored one) or a backfill. */
    private fun syncBars(series: MarketSeries, today: LocalDate): Int {
        val from = store.bars.latestDate(series.secid, series.board) ?: today.minusDays(BACKFILL_DAYS)
        val bars = moex.history(series.market, series.board, series.secid, from, today)
        store.bars.saveAll(bars)
        return bars.size
    }

    /** Catalogue entries of the positions in the latest stored snapshot of every active account. */
    private fun heldInstruments(): List<Instrument> {
        val uids = accounts.findAllActive()
            .mapNotNull { account -> snapshots.findLatest(account.id!!) }
            .flatMap { snapshot -> snapshot.positions.map { it.instrumentUid } }
            .toSet()
        return instruments.findByUids(uids)
    }

    /** Days from [latest] (re-fetched) or `today − maxDays` till [today], never earlier than `today − maxDays`. */
    private fun daysFrom(latest: LocalDate?, today: LocalDate, maxDays: Long): List<LocalDate> {
        val earliest = today.minusDays(maxDays)
        var day = if (latest == null || latest < earliest) earliest else latest
        val days = mutableListOf<LocalDate>()
        while (day <= today) {
            days += day
            day = day.plusDays(1)
        }
        return days
    }

    companion object {
        private val log = LoggerFactory.getLogger(MarketDataSync::class.java)

        /** Backfill depth of a new series and of the key rate: 400 days hold the 250 trading days of a drawdown. */
        private const val BACKFILL_DAYS = 400L
        private const val RECENT_DAYS = 10L
        private const val CURVE_REPAIR_BATCH = 10
        internal val REFERENCE_MAX_AGE: Duration = Duration.ofDays(7)

        /** Spec §7.1 indices (deviation 3: MOEXTL dropped; MCFTR, MOEXIT and MOEXRE are on board RTSI). */
        val INDICES: List<MarketSeries> =
            listOf("IMOEX", "RGBI", "RGBITR", "MOEXFN", "MOEXOG", "MOEXCH", "MOEXEU", "MOEXMM", "MOEXCN")
                .map { MarketSeries(MoexMarket.INDEX, "SNDX", it) } +
                listOf("MCFTR", "MOEXIT", "MOEXRE").map { MarketSeries(MoexMarket.INDEX, "RTSI", it) }

        /** MOEX series of a held instrument: T-Invest classCode is the MOEX board and the ticker is the secid. */
        fun seriesOf(instrument: Instrument): MarketSeries? =
            MoexMarket.ofBoard(instrument.classCode)?.let { MarketSeries(it, instrument.classCode, instrument.ticker) }
    }

    fun syncInstrument(instrument: Instrument): MarketSyncReport = lock.withLock {
        val now = clock.instant()
        val today = now.moscowDate()
        val warnings = mutableListOf<String>()
        var savedBars = 0
        val series = seriesOf(instrument) ?: return@withLock MarketSyncReport(0, emptyList())
        attempt(warnings) { savedBars += syncBars(series, today) }

        val secid = series.secid
        val staleBefore = now.minus(REFERENCE_MAX_AGE)
        val knownInfo = store.securityInfo.findBySecids(listOf(secid)).singleOrNull()
        if (knownInfo == null || knownInfo.fetchedAt <= staleBefore) {
            attempt(warnings) {
                val info = moex.securityInfo(secid) ?: throw MarketDataException("MOEX ISS has no description of $secid")
                store.securityInfo.upsert(info)
            }
        }
        if (instrument.type == InstrumentType.BOND && series.market == MoexMarket.BONDS) {
            val knownSchedule = store.bondSchedules.findBySecids(listOf(secid)).singleOrNull()
            if (knownSchedule == null || knownSchedule.fetchedAt <= staleBefore) {
                attempt(warnings) { store.bondSchedules.upsert(moex.bondSchedule(secid)) }
            }
        }
        MarketSyncReport(savedBars, warnings)
    }

    private inline fun attempt(warnings: MutableList<String>, block: () -> Unit) {
        try {
            block()
        } catch (e: MarketDataException) {
            log.warn("Market data request failed: {}", e.message, e)
            warnings += e.message ?: e.javaClass.simpleName
        }
    }
}
