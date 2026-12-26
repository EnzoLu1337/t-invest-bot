package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.time.moscowDate

data class IndexQuote(val series: MarketSeries, val stats: InstrumentStats?, val freshness: Freshness)

/** Current key rate; [since] and [previousPercent] are set when the stored window contains the last change. */
data class KeyRateView(
    val percent: BigDecimal,
    val since: LocalDate?,
    val previousPercent: BigDecimal?,
    val asOf: LocalDate? = null,
)

/** CBR official rate with the change against the previous stored date. */
data class FxQuote(val rate: OfficialFx, val change: Ratio?)

/** G-curve yield at one tenor, percent; [change] against the previous stored date. */
data class CurveTenor(val tenorYears: BigDecimal, val yieldPercent: BigDecimal, val change: Pp?)

data class MarketSnapshot(
    val takenAt: Instant,
    val indices: List<IndexQuote>,
    val keyRate: KeyRateView?,
    val fx: List<FxQuote>,
    val curveDate: LocalDate?,
    val curve: List<CurveTenor>,
    val exchangeCny: IndexQuote? = null,
    val breadth: MarketBreadth? = null,
    val commodities: List<CommodityFuture> = emptyList(),
)

/** Spec §7.1 market and macro overview from stored market data. */
class MarketOverview(private val store: MarketStore, private val clock: Clock) {

    fun snapshot(): MarketSnapshot = snapshot(clock.instant())

    fun snapshot(now: Instant): MarketSnapshot {
        val today = now.moscowDate()
        val indices = MarketDataSync.INDICES.map { series ->
            val bars = store.bars.findRange(series.secid, series.board, today.minusDays(INDEX_DAYS), today)
                .filter { it.secid == series.secid && it.board == series.board &&
                    it.unit == ru.enzolu.invest.domain.market.QuoteUnit.POINTS }
            val stats = InstrumentStats.of(bars)
            IndexQuote(series, stats, MarketCalendar.freshness(stats?.lastDate, now, bond = false))
        }
        val exchangeStats = InstrumentStats.of(store.bars.findRange(MarketDataSync.CNY_RUB.secid,
            MarketDataSync.CNY_RUB.board, today.minusDays(INDEX_DAYS), today))
        val curveDates = store.gCurve.latestDates(2).filter { it <= today }
        return MarketSnapshot(
            takenAt = now,
            indices = indices,
            keyRate = keyRate(today),
            fx = fx(today),
            curveDate = curveDates.firstOrNull(),
            curve = curve(curveDates),
            exchangeCny = exchangeStats?.let {
                IndexQuote(MarketDataSync.CNY_RUB, it, MarketCalendar.freshness(it.lastDate, now, bond = false))
            },
            breadth = store.breadth?.latest(),
            commodities = store.commodities?.latest().orEmpty(),
        )
    }

    private fun keyRate(today: LocalDate): KeyRateView? {
        val rates = store.keyRates.findRange(today.minusDays(KEY_RATE_DAYS), today).sortedBy { it.date }
        val current = rates.lastOrNull() ?: return null
        val run = rates.takeLastWhile { it.percent.compareTo(current.percent) == 0 }
        val previous = rates.getOrNull(rates.size - run.size - 1)
        return KeyRateView(current.percent, previous?.let { run.first().date }, previous?.percent, asOf = current.date)
    }

    private fun fx(today: LocalDate): List<FxQuote> {
        val rows = store.fxRates.findRange(today.minusDays(FX_DAYS), today)
        return FX_CURRENCIES.mapNotNull { currency ->
            val rates = rows.filter { it.currency == currency }.sortedBy { it.date }
            val last = rates.lastOrNull() ?: return@mapNotNull null
            val previous = rates.getOrNull(rates.size - 2)
            FxQuote(last, previous?.let { Ratio(last.rubPerUnit.divide(it.rubPerUnit, BigMath.MC) - BigDecimal.ONE) })
        }
    }

    /** [dates] are the newest stored curve dates, newest first. */
    private fun curve(dates: List<LocalDate>): List<CurveTenor> {
        val current = dates.firstOrNull()?.let(store.gCurve::findOn).orEmpty()
        val previous = dates.getOrNull(1)?.let(store.gCurve::findOn).orEmpty()
        return TENORS.mapNotNull { tenor ->
            val point = current.firstOrNull { it.tenorYears.compareTo(tenor) == 0 } ?: return@mapNotNull null
            val before = previous.firstOrNull { it.tenorYears.compareTo(tenor) == 0 }
            CurveTenor(point.tenorYears, point.yieldPercent, before?.let { Pp(point.yieldPercent - it.yieldPercent) })
        }
    }

    private companion object {
        /** Calendar days of index bars: enough for the last close and the day change. */
        const val INDEX_DAYS = 30L
        /** Calendar days searched for the last key rate change; equals the sync backfill depth. */
        const val KEY_RATE_DAYS = 400L
        /** Calendar days searched for the last CBR rates and the previous ones. */
        const val FX_DAYS = 10L
        val FX_CURRENCIES = listOf(CurrencyCode.USD, CurrencyCode.CNY, CurrencyCode("EUR"))
        val TENORS: List<BigDecimal> = listOf(1, 3, 5, 10).map { BigDecimal(it) }
    }
}
