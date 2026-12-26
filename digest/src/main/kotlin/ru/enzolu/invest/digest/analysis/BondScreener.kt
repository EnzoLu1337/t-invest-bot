package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Clock
import java.time.LocalDate
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.port.BondBoard
import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.BondCatalogue
import ru.enzolu.invest.domain.port.BondClose
import ru.enzolu.invest.domain.port.BondListing
import ru.enzolu.invest.domain.port.BondNeed
import ru.enzolu.invest.domain.port.BondScreen

class BondScreener(
    private val broker: BondCatalogue,
    private val board: BondBoard,
    private val curve: (LocalDate) -> List<GCurvePoint>,
    private val info: (Instrument) -> SecurityInfo?,
    private val bars: (Instrument, LocalDate, LocalDate) -> List<DailyBar>,
    private val refresh: ((Instrument) -> Unit)?,
    private val latest: (String) -> RatingCheck?,
    private val clock: Clock,
) {
    val ratingsEnabled get() = refresh != null

    /** Resolve a screened UID back to the exact catalogue instrument. */
    fun instrument(uid: ru.enzolu.invest.domain.instrument.InstrumentUid): Instrument? =
        broker.listings().singleOrNull { it.instrument.uid == uid }?.instrument

    /** Read one exact MOEX bond bar used for dirty-price reconstruction. */
    fun bar(instrument: Instrument, date: LocalDate): DailyBar? =
        bars(instrument, date, date).singleOrNull { it.secid == instrument.ticker &&
            it.board == instrument.classCode && it.date == date }

    fun securityInfo(instrument: Instrument): SecurityInfo? = info(instrument)

    fun grade(isin: String): CreditRating? {
        if (!ratingsEnabled || !validIsin(isin)) return null
        val check = latest(isin)?.takeIf { it.isin == isin } ?: return null
        return check.confirmedAssignment(clock.instant())?.grade?.let(CreditRating::parse)
    }

    fun confirmedRating(isin: String): RatingInfo? {
        if (!ratingsEnabled || !validIsin(isin)) return null
        val row = latest(isin)?.takeIf { it.isin == isin }?.confirmedAssignment(clock.instant()) ?: return null
        return row.grade?.let(CreditRating::parse)?.let { RatingInfo(it, row.agency, row.published) }
    }

    private data class Ranked(val issue: BondListing, val row: BondClose, val benchmark: BigDecimal, val fits: Boolean)

    private fun sessionCurve(date: LocalDate, rows: List<GCurvePoint>): List<GCurvePoint>? =
        rows.sortedBy { it.tenorYears }.takeIf { points ->
            points.size >= 2 && points.all { it.date == date && it.tenorYears.signum() > 0 } &&
                points.zipWithNext().all { (a, b) -> a.tenorYears < b.tenorYears }
        }

    /** Reuse screening interpolation without fetching a second public curve for a private candidate. */
    internal fun storedBenchmark(date: LocalDate, rows: List<GCurvePoint>, days: Int): BigDecimal? {
        val points = sessionCurve(date, rows) ?: return null
        if (days <= 0 || points.any { it.yieldPercent.signum() <= 0 }) return null
        return benchmark(points, days)
    }

    private fun benchmark(points: List<GCurvePoint>, days: Int): BigDecimal? {
        val years = days.toBigDecimal().divide(365.toBigDecimal(), BigMath.MC)
        val low = points.lastOrNull { it.tenorYears <= years } ?: return null
        val high = points.firstOrNull { it.tenorYears >= years } ?: return null
        if (low == high) return low.yieldPercent
        return low.yieldPercent + ((years - low.tenorYears) * (high.yieldPercent - low.yieldPercent))
            .divide(high.tenorYears - low.tenorYears, BigMath.MC)
    }

    fun select(week: LocalDate, date: LocalDate, need: BondNeed, kinds: Set<String>, horizonYears: Int,
        minimum: BigDecimal, limit: Int, eligible: (BondCandidate) -> Boolean): BondScreen {
        val points = requireNotNull(sessionCurve(date, curve(date)))
        val catalogue = broker.listings().associateBy { it.instrument.classCode to it.instrument.ticker }
        require(catalogue.isNotEmpty())
        val dates = generateSequence(date, MarketCalendar::previousTradingDay).take(20).toList()
        val boards = buildList {
            if ("ofz" in kinds) add("TQOB")
            if ("corporate" in kinds && ratingsEnabled) add("TQCB")
        }
        var checked = 0
        var ratings = 0
        val picks = boards.map { code ->
            val public = board.closes(code, date).mapNotNull { row ->
                val listing = catalogue[code to row.ticker] ?: return@mapNotNull null
                val instrument = listing.instrument
                if (instrument.flags.isNotEmpty() || (code == "TQOB") != (instrument.sector == "government"))
                    return@mapNotNull null
                val base = benchmark(points, row.durationDays) ?: return@mapNotNull null
                Ranked(listing, row, base, row.durationDays <= horizonYears * 365L)
            }.sortedWith(compareByDescending<Ranked> { it.row.turnover >= minimum }.thenByDescending { it.fits }
                .thenByDescending { it.row.yieldPercent - it.benchmark }.thenByDescending { it.row.turnover }
                .thenBy { it.row.ticker }).take(15)
            checked += public.size
            // Complete public lookups before applying any owner-specific filters.
            val ranked = public.mapNotNull { candidate(it, dates, minimum) }
                .sortedWith(compareByDescending<BondCandidate> { it.score }.thenByDescending { it.spread }
                    .thenByDescending { it.turnover }.thenBy { it.ticker })
            if (code == "TQOB") ranked.filter(eligible)
            else ranked.take(10).mapNotNull { item ->
                ratings++
                requireNotNull(refresh)(catalogue.getValue(code to item.ticker).instrument)
                grade(item.isin)?.let { item.copy(rating = it.grade) }
            }.filter(eligible).distinctBy { it.issuer }
        }
        val candidates = (0 until (picks.maxOfOrNull { it.size } ?: 0)).flatMap { index ->
            picks.mapNotNull { it.getOrNull(index) }
        }.take(limit)
        return BondScreen(week, date, need, checked, ratings, candidates)
    }

    private fun candidate(rank: Ranked, dates: List<LocalDate>, minimum: BigDecimal): BondCandidate? {
        val issue = rank.issue.instrument
        val meta = info(issue) ?: return null
        val ofz = issue.classCode == "TQOB"
        val validType = if (ofz) meta.securityType == "ofz_bond"
            else meta.securityType in setOf("exchange_bond", "corporate_bond")
        if (meta.secid != issue.ticker || !validType ||
            meta.qualifiedOnly == null || meta.hasDefault || meta.hasTechnicalDefault) return null
        val profile = ProfileBuilder.build(issue, meta, null, null, clock.instant())
        if (!profile.issuerKnown || profile.issuerGroup.value.isBlank() || !profile.bondFeaturesKnown ||
            profile.bondFeatures?.value?.isEmpty() != true) return null
        val series = bars(issue, dates.last(), dates.first()).sortedByDescending { it.date }
        if (series.map { it.date } != dates || series.any { it.secid != issue.ticker || it.board != issue.classCode ||
                it.unit != QuoteUnit.PERCENT_OF_NOMINAL || (it.tradedValue?.signum() ?: -1) < 0 }) return null
        val last = series.first()
        val row = rank.row
        if (last.durationDays != row.durationDays || last.yieldPercent != row.yieldPercent || last.tradedValue != row.turnover)
            return null
        val average = InstrumentStats.of(series)?.averageTradedValue20 ?: return null
        if (average < minimum || average.signum() <= 0) return null
        return BondCandidate(issue.uid, issue.ticker, issue.isin ?: return null, issue.sector ?: return null,
            profile.issuerGroup.value, profile.qualifiedOnly, rank.issue.forIis, issue.classCode, row.maturity,
            row.yieldPercent, row.durationDays, rank.benchmark, average, null, rank.fits,
            minimum.signum() > 0 && average >= minimum * BigDecimal.TWO)
    }
}
