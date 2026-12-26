package ru.enzolu.invest.digest.collect

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CbrPort
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketBreadthRepository
import ru.enzolu.invest.domain.port.CommodityFutureRepository
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.OperationRepository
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
    val breadth: MarketBreadthRepository? = null,
    val commodities: CommodityFutureRepository? = null,
)

/** A MOEX series the bot keeps daily bars for. */
data class MarketSeries(val market: MoexMarket, val board: String, val secid: String)

/** Compare persisted main-session dates, independently of request and upsert counts. */
data class CloseObservation(val series: MarketSeries, val stored: LocalDate?, val expected: LocalDate, val ready: Boolean) {
    fun warning(): String {
        val label = when {
            series in MarketDataSync.INDICES || series == MarketDataSync.CNY_RUB -> "${series.secid}/${series.board}"
            else -> "Бумага на ${series.board}"
        }
        val format = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
        return "$label · ожидается закрытие ${format.format(expected)}, сохранено ${stored?.let(format::format) ?: "нет данных"}"
    }
}

fun MarketSeries.closeObservation(now: Instant, stored: LocalDate?): CloseObservation {
    val state = MarketCalendar.freshness(stored, now, market == MoexMarket.BONDS)
    return CloseObservation(this, stored, MarketCalendar.expectedCloseDate(now),
        state == ru.enzolu.invest.digest.analysis.Freshness.FRESH || state == ru.enzolu.invest.digest.analysis.Freshness.LAGGING)
}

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
    private val operations: OperationRepository,
    private val history: ru.enzolu.invest.domain.port.RecommendationHistory? = null,
) {
    private val lock = ReentrantLock()
    private var lastCurveGapAttempt: LocalDate? = null // Guarded by lock; only the scan order depends on it.
    private data class BarGap(val day: LocalDate, val series: MarketSeries,
        val through: LocalDate = day, val missing: Set<LocalDate> = setOf(day))
    private var lastBarGapAttempt: BarGap? = null

    fun sync(): MarketSyncReport = lock.withLock {
        val now = clock.instant()
        val today = now.moscowDate()
        val warnings = mutableListOf<String>()

        store.breadth?.let { repository ->
            attempt(warnings) {
                moex.breadth(today)?.takeIf { it.date == today }?.let(repository::save)
            }
        }
        store.commodities?.let { repository ->
            attempt(warnings) {
                moex.commodityFutures(today).filter { it.date <= today }.let(repository::saveAll)
            }
        }

        val heldSeries = heldInstruments().mapNotNull { instrument -> seriesOf(instrument)?.let { instrument to it } }
        var savedBars = 0
        val incremental = mutableMapOf<MarketSeries, LocalDate>()
        val fetched = mutableListOf<MarketSeries>()
        (INDICES + listOf(CNY_RUB) + heldSeries.map { (_, series) -> series }).distinct().forEach { series ->
            attempt(warnings) {
                val latest = store.bars.latestDate(series.secid, series.board)
                savedBars += syncBars(series, today, latest)
                fetched += series
                if (latest != null && series.market != MoexMarket.INDEX) incremental[series] = latest
            }
        }

        val expected = MarketCalendar.expectedCloseDate(now)
        val current = heldSeries.map { it.second }.distinct().filter { it.board == "TQBR" && expected == today }
        current.forEach { enrichSession(it, today, warnings) }

        val staleBefore = now.minus(REFERENCE_MAX_AGE)
        val bondSecids = heldSeries.filter { (instrument, series) ->
            instrument.type == InstrumentType.BOND && series.market == MoexMarket.BONDS
        }.map { (_, series) -> series.secid }.toSet()
        val freshSchedules = store.bondSchedules.findBySecids(bondSecids)
            .filter { it.fetchedAt > staleBefore }.map { it.secid }.toSet()
        (bondSecids - freshSchedules).forEach { secid ->
            attempt(warnings) {
                val schedule = moex.bondSchedule(secid)
                if (schedule.secid != secid) throw MarketDataException("MOEX ISS bond schedule returned ${schedule.secid} for $secid")
                store.bondSchedules.upsert(schedule)
            }
        }

        val infoSecids = heldSeries.map { (_, series) -> series.secid }.toSet()
        val freshInfos = store.securityInfo.findBySecids(infoSecids)
            .filter { it.fetchedAt > staleBefore }.map { it.secid }.toSet()
        (infoSecids - freshInfos).forEach { secid ->
            attempt(warnings) {
                val info = moex.securityInfo(secid) ?: throw MarketDataException("MOEX ISS has no description of $secid")
                if (info.secid != secid) throw MarketDataException("MOEX ISS security info returned ${info.secid} for $secid")
                store.securityInfo.upsert(info)
            }
        }

        val curveDates = store.gCurve.latestDates(BACKFILL_DAYS.toInt() + 1).filter { it <= today }.toSet()
        val recent = daysFrom(curveDates.maxOrNull(), today, RECENT_DAYS)
        recent.filter(MarketCalendar::isTradingDay).forEach { day ->
            attempt(warnings) { store.gCurve.saveAll(curvePoints(day)) }
        }
        daysFrom(store.fxRates.latestDate(), today, RECENT_DAYS)
            .forEach { day -> attempt(warnings) { store.fxRates.saveAll(officialRates(day)) } }
        attempt(warnings) {
            val from = store.keyRates.latestDate() ?: today.minusDays(BACKFILL_DAYS)
            store.keyRates.saveAll(keyRates(from, today))
        }

        // Repair history only after current market and CBR data have been collected.
        repairCurveGaps(today, recent.first(), curveDates, warnings)
        val sold = soldSeries(today).minus(heldSeries.map { it.second }.toSet())
        savedBars += repairBarGaps(today, incremental, sold, warnings)
        repairSessions(today, expected, current.toSet(), warnings)
        fetched.forEach { series ->
            val close = series.closeObservation(now, store.bars.latestDate(series.secid, series.board))
            if (!close.ready) warnings += close.warning()
        }
        log.info("Market data synced: {} bars, {} warnings", savedBars, warnings.size)
        MarketSyncReport(savedBars, warnings)
    }

    // Keep aggregate turnover and legal close independent from session-specific extrema.
    private fun enrichSession(series: MarketSeries, day: LocalDate, warnings: MutableList<String>, recover: Boolean = false) {
        attempt(warnings) {
            val stored = store.bars.findRange(series.secid, series.board, day, day).singleOrNull()
            val bar = stored ?: if (recover) historyBars(series, day, day).singleOrNull() ?: return@attempt else return@attempt
            if (bar.main != null) return@attempt
            val main = moex.mainSession(series.secid, day) ?: return@attempt
            if (main.close == bar.close) store.bars.saveAll(listOf(bar.copy(main = main)))
        }
    }

    private fun repairSessions(
        today: LocalDate, through: LocalDate, attempted: Set<MarketSeries>, warnings: MutableList<String>,
    ) {
        val source = history ?: return
        // A later review may hide the official entry from the combined reporting view.
        val outstanding = (source.officialUnsettled(today) + source.unsettled(today))
            .distinctBy { it.createdRunId to it.draft.uid }
        for (item in outstanding) {
            if (item.draft.trade?.levels == null) continue
            val issued = item.deliveredAt?.moscowDate() ?: continue
            val last = minOf(through, item.draft.validUntil)
            if (last <= issued) continue
            val series = MarketSeries(requireNotNull(MoexMarket.ofBoard("TQBR")), "TQBR", item.draft.code)
            val known = store.bars.findRange(series.secid, series.board, issued.plusDays(1), last)
                .filter { it.main != null }.mapTo(hashSetOf()) { it.date }
            generateSequence(MarketCalendar.nextTradingDay(issued), MarketCalendar::nextTradingDay)
                .takeWhile { it <= last }.filterNot { it in known || it == today && series in attempted }
                .take(BAR_REPAIR_BATCH).forEach { enrichSession(series, it, warnings, recover = true) }
        }
    }

    private fun soldSeries(today: LocalDate): Map<MarketSeries, LocalDate> {
        val from = today.minusDays(BACKFILL_DAYS).atStartOfDay(MOSCOW).toInstant()
        val sales = accounts.findAllActive().filter { it.kind == AccountKind.REAL && it.brokerType != BrokerAccountType.DFA }
            .flatMap { account ->
                val latest = snapshots.findLatest(account.id!!) ?: return@flatMap emptyList()
                operations.findSince(latest.accountId, from).filter {
                    it.ts <= latest.takenAt && it.state == OperationState.EXECUTED &&
                        (it.type == OperationType.SELL || it.type == OperationType.REPAYMENT)
                }
            }.mapNotNull { op -> op.instrumentUid?.let { it to op.ts.moscowDate() } }
            .groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
        if (sales.isEmpty()) return emptyMap()
        return instruments.findByUids(sales.keys).mapNotNull { instrument ->
            seriesOf(instrument)?.takeUnless { it.market == MoexMarket.INDEX }?.let { it to sales.getValue(instrument.uid) }
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
    }

    private fun repairBarGaps(
        today: LocalDate,
        incremental: Map<MarketSeries, LocalDate>,
        sold: Map<MarketSeries, LocalDate>,
        warnings: MutableList<String>,
    ): Int {
        if (incremental.isEmpty() && sold.isEmpty()) return 0
        val from = today.minusDays(BACKFILL_DAYS)
        val sessions = store.bars.findRange("IMOEX", "SNDX", from, today).map { it.date }.toSet()
        val gaps = incremental.flatMap { (series, latest) ->
            if (latest <= from) return@flatMap emptyList()
            val stored = store.bars.findRange(series.secid, series.board, from, latest).map { it.date }.toSet()
            // Include sessions before the first stored bar. An incomplete initial response can
            // otherwise leave the opening mark absent forever while later increments look healthy.
            sessions.filter { it < latest && it !in stored }.map { BarGap(it, series) }
        } + sold.flatMap { (series, exit) ->
            val stored = store.bars.findRange(series.secid, series.board, from, exit).map { it.date }.toSet()
            // Request calendar months, keeping the sale date local. A closed position needs no closing mark.
            sessions.filter { it < exit && it !in stored }.groupBy { it.withDayOfMonth(1) }.map { (month, missing) ->
                BarGap(maxOf(month, from), series, minOf(today, month.plusMonths(1).minusDays(1)), missing.toSet())
            }
        }
        // A session does not guarantee a trade. Rotate past empty responses and request only missing dates.
        val yearStart = today.withDayOfYear(1)
        val opening = sessions.filter { it < yearStart && it >= yearStart.minusDays(8) }.maxOrNull()
        val order = compareByDescending<BarGap> { opening != null && opening in it.missing }
            .thenByDescending { it.day }.thenBy { it.series.board }.thenBy { it.series.secid }
        val cursor = lastBarGapAttempt
        val (later, earlier) = gaps.sortedWith(order).partition { cursor == null || order.compare(it, cursor) > 0 }
        var saved = 0
        (later + earlier).take(BAR_REPAIR_BATCH).forEach { gap ->
            val (day, series) = gap
            attempt(warnings) {
                val bars = historyBars(series, day, gap.through).filter { it.date in gap.missing }
                store.bars.saveAll(bars)
                saved += bars.size
            }
            lastBarGapAttempt = gap
        }
        return saved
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
            .filter { MarketCalendar.isTradingDay(it) && it !in stored }
        // Rotate past failed or unpublished curves so they cannot block other gaps on later runs.
        val cursor = lastCurveGapAttempt
        val (later, earlier) = gaps.partition { cursor == null || it > cursor }
        (later + earlier).take(CURVE_REPAIR_BATCH).forEach { day ->
            attempt(warnings) { store.gCurve.saveAll(curvePoints(day)) }
            lastCurveGapAttempt = day
        }
    }

    private fun curvePoints(day: LocalDate): List<GCurvePoint> {
        val points = moex.gCurve(day).filter { it.date == day }
        val duplicate = points.groupingBy { it.tenorYears }.eachCount().entries.firstOrNull { it.value > 1 }?.key
        if (duplicate != null) {
            throw MarketDataException("MOEX ISS G-curve returned duplicate tenor ${duplicate.stripTrailingZeros().toPlainString()} for $day")
        }
        return points
    }

    private fun officialRates(day: LocalDate): List<OfficialFx> {
        val rates = cbr.fxRates(day)
        val dates = rates.map { it.date }.distinct()
        if (dates.size > 1) {
            throw MarketDataException("CBR official rates returned mixed dates for $day")
        }
        if (rates.any { it.date > day }) {
            throw MarketDataException("CBR official rates returned a future date for $day")
        }
        val duplicate = rates.groupingBy { it.date to it.currency }.eachCount().entries.firstOrNull { it.value > 1 }?.key
        if (duplicate != null) {
            throw MarketDataException("CBR official rates returned duplicate ${duplicate.second.code} for $day")
        }
        return rates
    }

    private fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate> {
        val rates = cbr.keyRates(from, till)
        val outside = rates.firstOrNull { it.date !in from..till }
        if (outside != null) {
            throw MarketDataException("CBR key rates returned date ${outside.date} outside $from..$till")
        }
        val duplicate = rates.groupingBy { it.date }.eachCount().entries.firstOrNull { it.value > 1 }?.key
        if (duplicate != null) {
            throw MarketDataException("CBR key rates returned duplicate date $duplicate")
        }
        return rates
    }


    /** Bars from the latest stored date (re-fetched: a corrected close replaces the stored one) or a backfill. */
    private fun syncBars(series: MarketSeries, today: LocalDate, latest: LocalDate? = store.bars.latestDate(series.secid, series.board)): Int {
        val from = latest ?: today.minusDays(BACKFILL_DAYS)
        val bars = historyBars(series, from, today)
        store.bars.saveAll(bars)
        return bars.size
    }

    private fun historyBars(series: MarketSeries, from: LocalDate, till: LocalDate): List<DailyBar> {
        val bars = moex.history(series.market, series.board, series.secid, from, till).filter {
            it.date in from..till &&
                it.board == series.board &&
                it.secid == series.secid &&
                it.unit == series.market.unit
        }
        val duplicate = bars.groupingBy { it.date }.eachCount().entries.firstOrNull { it.value > 1 }?.key
        if (duplicate != null) {
            throw MarketDataException("MOEX ISS history returned duplicate ${series.secid}/${series.board} row for $duplicate")
        }
        return bars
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
        private const val BAR_REPAIR_BATCH = 3
        internal val REFERENCE_MAX_AGE: Duration = Duration.ofDays(7)

        /** Spec §7.1 indices (deviation 3: MOEXTL dropped; MCFTR, MOEXIT and MOEXRE are on board RTSI). */
        val INDICES: List<MarketSeries> =
            listOf("IMOEX", "RGBI", "RGBITR", "MOEXFN", "MOEXOG", "MOEXCH", "MOEXEU", "MOEXMM", "MOEXCN")
                .map { MarketSeries(MoexMarket.INDEX, "SNDX", it) } +
                listOf("MCFTR", "MOEXIT", "MOEXRE").map { MarketSeries(MoexMarket.INDEX, "RTSI", it) }
        val CNY_RUB = MarketSeries(MoexMarket.CURRENCY, "CETS", "CNYRUB_TOM")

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
        if (series.board == "TQBR" && MarketCalendar.expectedCloseDate(now) == today)
            enrichSession(series, today, warnings)

        val secid = series.secid
        val staleBefore = now.minus(REFERENCE_MAX_AGE)
        val knownInfo = store.securityInfo.findBySecids(listOf(secid)).singleOrNull()
        if (knownInfo == null || knownInfo.fetchedAt <= staleBefore) {
            attempt(warnings) {
                val info = moex.securityInfo(secid) ?: throw MarketDataException("MOEX ISS has no description of $secid")
                if (info.secid != secid) throw MarketDataException("MOEX ISS security info returned ${info.secid} for $secid")
                store.securityInfo.upsert(info)
            }
        }
        if (instrument.type == InstrumentType.BOND && series.market == MoexMarket.BONDS) {
            val knownSchedule = store.bondSchedules.findBySecids(listOf(secid)).singleOrNull()
            if (knownSchedule == null || knownSchedule.fetchedAt <= staleBefore) {
                attempt(warnings) {
                    val schedule = moex.bondSchedule(secid)
                    if (schedule.secid != secid) throw MarketDataException("MOEX ISS bond schedule returned ${schedule.secid} for $secid")
                    store.bondSchedules.upsert(schedule)
                }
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
