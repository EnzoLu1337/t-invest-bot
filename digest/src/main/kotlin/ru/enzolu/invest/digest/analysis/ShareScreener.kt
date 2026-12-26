package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.port.BroadMarketIndex
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.ShareMetric
import ru.enzolu.invest.domain.port.ShareMetrics
import ru.enzolu.invest.domain.port.ShareNeed
import ru.enzolu.invest.domain.port.ShareScreen

// Persisted rows include risk flags alongside positive criteria.
private val scoringReasons = setOf("PE", "ROE", "YIELD", "DEBT", "LIQUID")
internal val ScreenCandidate.shareScore: Int get() = reasons.count(scoringReasons::contains)
internal val sharePreference = compareByDescending<ScreenCandidate> { it.shareScore }
    .thenByDescending { it.turnover }.thenBy { it.ticker }

internal class MissingShareData : IllegalArgumentException()

internal fun shareNeed(shares: BigDecimal, cash: BigDecimal, total: BigDecimal, target: BigDecimal,
    band: BigDecimal, cashTarget: BigDecimal): ShareNeed? = when {
    total.signum() <= 0 || shares.signum() < 0 || cash.signum() < 0 -> null
    shares < total * (target - band) -> ShareNeed.UNDERWEIGHT
    shares < total * target && cash > total * cashTarget -> ShareNeed.EXCESS_CASH
    else -> null
}

class ShareScreener(
    private val index: BroadMarketIndex,
    private val broker: ShareMetrics,
    private val info: (String) -> SecurityInfo?,
    private val bars: (String, LocalDate, LocalDate) -> List<DailyBar>,
    private val actions: InstrumentActionsSource,
) {
    private data class Ranked(val row: ShareMetric, val median: BigDecimal, val reasons: Set<String>)
    private data class Shortlist(val members: Int, val priced: Int, val leaders: List<Ranked>)
    private data class PublicPrices(
        val screenedOn: LocalDate,
        val session: LocalDate,
        val shortlist: Shortlist?,
        val prices: Map<ShareMetric, DailyBar>,
        val retryAfter: Instant,
    )
    private var cached: PublicPrices? = null

    private fun List<BigDecimal>.median(): BigDecimal? {
        if (size < 3) return null
        val sorted = sorted()
        return (sorted[(size - 1) / 2] + sorted[size / 2]).divide(BigDecimal.TWO)
    }

    private fun rank(peers: List<ShareMetric>): List<Ranked> {
        val median = peers.map { it.pe }.median() ?: return emptyList()
        val roe = peers.mapNotNull { it.roe }.median()
        val yield = peers.mapNotNull { it.dividendYield }.median()
        return peers.filter { it.pe < median && it.roe?.signum() == 1 }.map { row ->
            val reasons = buildSet {
                add("PE")
                if (roe != null && requireNotNull(row.roe) >= roe) add("ROE")
                if (yield != null && row.dividendYield?.let { it > yield } == true) add("YIELD")
                if (row.sector != "financial" && row.netDebtToEbitda?.let { it.signum() > 0 && it <= BigDecimal.TWO } == true) add("DEBT")
            }
            Ranked(row, median, reasons)
        }
    }

    private fun shortlist(date: LocalDate): Shortlist {
        val codes = index.constituents(date)
        val rows = broker.screen(codes)
        require(rows.isNotEmpty() && rows.all { it.ticker in codes } && rows.distinctBy { it.ticker }.size == rows.size)
        // The public lookup order must not reveal private holdings or exclusions.
        val leaders = rows.groupBy { it.sector }.values.flatMap(::rank)
            .sortedWith(compareByDescending<Ranked> { it.reasons.size }.thenBy { it.row.pe }.thenBy { it.row.ticker })
            .take(12)
        return Shortlist(codes.size, rows.size, leaders)
    }

    /** Rebuild only after a restart. Never pass private exclusions or positions to a quote source. */
    @Synchronized
    internal fun publicCloses(screenedOn: LocalDate, now: Instant): Map<ShareMetric, DailyBar> {
        val session = MarketCalendar.expectedCloseDate(now)
        val known = cached?.takeIf { it.screenedOn == screenedOn }
        val current = known?.takeIf { it.session == session }
        if (current != null && now < current.retryAfter) return current.prices
        val public = known?.shortlist ?: candidateRead { shortlist(screenedOn) }
        val prices = current?.prices.orEmpty().toMutableMap()
        for ((row) in public?.leaders.orEmpty()) {
            if (row in prices) continue
            val bar = candidateRead { bars(row.ticker, session, session) }?.singleOrNull() ?: continue
            if (bar.secid == row.ticker && bar.board == "TQBR" && bar.date == session &&
                bar.unit == QuoteUnit.CURRENCY && bar.tradedValue?.signum() == 1) prices[row] = bar
        }
        val complete = public != null && prices.size == public.leaders.size
        cached = PublicPrices(screenedOn, session, public, prices, if (complete) Instant.MAX else now.plusSeconds(3600))
        return prices
    }

    @Synchronized
    fun select(week: LocalDate, date: LocalDate, need: ShareNeed, minimum: BigDecimal, limit: Int,
        eligible: (ScreenCandidate) -> Boolean): ShareScreen {
        val public = shortlist(date)
        val prices = mutableMapOf<ShareMetric, DailyBar>()
        val dates = generateSequence(date, MarketCalendar::previousTradingDay).take(250).toList()
        val splits = actions.load()
        var defaults = 0
        var usableTurnover = false
        val candidates = public.leaders.mapNotNull { ranked ->
            val row = ranked.row
            val meta = info(row.ticker) ?: return@mapNotNull null
            if (meta.secid != row.ticker) return@mapNotNull null
            if (meta.hasDefault || meta.hasTechnicalDefault) {
                defaults++
                return@mapNotNull null
            }
            val issuer = meta.emitterId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (meta.qualifiedOnly == null) return@mapNotNull null
            val series = bars(row.ticker, dates.last(), date).sortedByDescending { it.date }
            if (series.any { it.secid != row.ticker || it.board != "TQBR" || it.unit != QuoteUnit.CURRENCY } ||
                series.take(20).map { it.date } != dates.take(20) ||
                series.take(20).any { (it.tradedValue?.signum() ?: -1) < 0 }) return@mapNotNull null
            val stats = InstrumentStats.of(series, splits?.splits(row.uid)) ?: return@mapNotNull null
            val average = stats.averageTradedValue20 ?: return@mapNotNull null
            usableTurnover = true
            if (series.first().tradedValue?.signum() == 1) prices[row] = series.first()
            if (average < minimum || average.signum() <= 0) return@mapNotNull null
            val drawdown = stats.drawdown250?.value?.takeIf { series.map { bar -> bar.date } == dates }
            val reasons = ranked.reasons.toMutableSet()
            if (minimum.signum() > 0 && average >= minimum * BigDecimal.TWO) reasons.add("LIQUID")
            if (drawdown != null && drawdown <= "-0.10".toBigDecimal()) reasons.add("DRAWDOWN")
            ScreenCandidate(row.uid, row.ticker, row.isin, row.sector, issuer, row.qualifiedOnly || meta.qualifiedOnly == true,
                row.pe, ranked.median, average, drawdown, reasons, row.dividendYield)
        }.filter(eligible).sortedWith(sharePreference).distinctBy { it.issuer }.take(limit)
        if (public.leaders.size > defaults && !usableTurnover) throw MissingShareData()
        cached = PublicPrices(date, date, public, prices, Instant.MAX)
        return ShareScreen(week, date, need, public.members, public.priced, public.leaders.size, candidates)
    }
}

/** Unavailable market data disables only the affected candidate. */
internal inline fun <T> candidateRead(load: () -> T): T? = try {
    load()
} catch (error: InterruptedException) {
    throw error
} catch (_: Exception) {
    null
}
