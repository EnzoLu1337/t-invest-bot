package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.analytics.portfolio.SplitHistory
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.MarketBarRepository

data class PriceMove(val uid: InstrumentUid, val ticker: String, val board: String, val change: Ratio)
data class PriceScan(val date: LocalDate, val checked: Int, val total: Int, val moves: List<PriceMove>)

internal fun scanPrices(
    syncs: List<AccountSync>, now: Instant, bars: MarketBarRepository, actions: InstrumentActions?,
): PriceScan {
    val end = MarketCalendar.expectedCloseDate(now)
    val window = generateSequence(end, MarketCalendar::previousTradingDay).take(21).toList().reversed()
    val held = syncs.flatMap { sync ->
        sync.snapshot.positions.filter { it.quantity.signum() != 0 }.mapNotNull { sync.instruments[it.instrumentUid] }
    }.distinctBy { it.uid }.filter { it.type in setOf(InstrumentType.SHARE, InstrumentType.ETF, InstrumentType.BOND) }
    var checked = 0
    val moves = mutableListOf<PriceMove>()
    for (instrument in held) {
        val series = MarketDataSync.seriesOf(instrument) ?: continue
        val bond = instrument.type == InstrumentType.BOND
        if (series.market != (if (bond) MoexMarket.BONDS else MoexMarket.SHARES)) continue
        val dates = if (bond) window.takeLast(2) else window
        val history = bars.findRange(series.secid, series.board, dates.first(), end).sortedBy { it.date }
        if (history.map { it.date } != dates || history.any {
                it.board != series.board || it.secid != series.secid || it.unit != series.market.unit
            }) continue
        val splits = if (bond) SplitHistory.NONE else actions?.splits(instrument.uid, now)
        val stats = InstrumentStats.of(history, splits) ?: continue
        val change = stats.dayChange ?: continue
        val threshold = if (bond) BigDecimal("0.01") else {
            val annual = stats.volatility20?.value ?: continue
            (annual * BigDecimal(2)).divide(BigMath.sqrt(BigDecimal(252)), BigMath.MC).max(BigDecimal("0.03"))
        }
        checked++
        if (change.value.abs() > threshold) moves += PriceMove(instrument.uid, series.secid, series.board, change)
    }
    return PriceScan(end, checked, held.size, moves.sortedByDescending { it.change.value.abs() })
}
