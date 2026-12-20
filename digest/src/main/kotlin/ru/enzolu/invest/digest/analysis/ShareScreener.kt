package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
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

    fun select(week: LocalDate, date: LocalDate, need: ShareNeed, minimum: BigDecimal, limit: Int,
        eligible: (ScreenCandidate) -> Boolean): ShareScreen {
        val codes = index.constituents(date)
        val rows = broker.screen(codes)
        require(rows.isNotEmpty() && rows.all { it.ticker in codes } && rows.distinctBy { it.ticker }.size == rows.size)
        // The public lookup order must not reveal private holdings or exclusions.
        val shortlist = rows.groupBy { it.sector }.values.flatMap(::rank)
            .sortedWith(compareByDescending<Ranked> { it.reasons.size }.thenBy { it.row.pe }.thenBy { it.row.ticker })
            .take(12)
        val dates = generateSequence(date, MarketCalendar::previousTradingDay).take(250).toList()
        val splits = actions.load()
        val candidates = shortlist.mapNotNull { ranked ->
            val row = ranked.row
            val meta = info(row.ticker) ?: return@mapNotNull null
            val issuer = meta.emitterId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (meta.secid != row.ticker || meta.hasDefault || meta.hasTechnicalDefault || meta.qualifiedOnly == null)
                return@mapNotNull null
            val series = bars(row.ticker, dates.last(), date).sortedByDescending { it.date }
            if (series.any { it.secid != row.ticker || it.board != "TQBR" || it.unit != QuoteUnit.CURRENCY } ||
                series.take(20).map { it.date } != dates.take(20) ||
                series.take(20).any { (it.tradedValue?.signum() ?: -1) < 0 }) return@mapNotNull null
            val stats = InstrumentStats.of(series, splits?.splits(row.uid)) ?: return@mapNotNull null
            val average = stats.averageTradedValue20 ?: return@mapNotNull null
            if (average < minimum || average.signum() <= 0) return@mapNotNull null
            val drawdown = stats.drawdown250?.value?.takeIf { series.map { bar -> bar.date } == dates }
            val reasons = ranked.reasons.toMutableSet()
            if (minimum.signum() > 0 && average >= minimum * BigDecimal.TWO) reasons.add("LIQUID")
            if (drawdown != null && drawdown <= "-0.10".toBigDecimal()) reasons.add("DRAWDOWN")
            ScreenCandidate(row.uid, row.ticker, row.isin, row.sector, issuer, row.qualifiedOnly || meta.qualifiedOnly == true,
                row.pe, ranked.median, average, drawdown, reasons, row.dividendYield)
        }.filter(eligible).sortedWith(compareByDescending<ScreenCandidate> { it.reasons.size }
            .thenByDescending { it.turnover }.thenBy { it.ticker }).distinctBy { it.issuer }.take(limit)
        return ShareScreen(week, date, need, codes.size, rows.size, shortlist.size, candidates)
    }
}
