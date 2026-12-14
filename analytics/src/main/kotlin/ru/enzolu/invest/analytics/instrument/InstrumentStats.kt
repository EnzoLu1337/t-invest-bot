package ru.enzolu.invest.analytics.instrument

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.portfolio.SplitHistory
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.Ratio

/** Price statistics from main-session closes (spec §7.2). A window that is not full gives null. */
data class InstrumentStats(
    val lastDate: LocalDate,
    val lastClose: BigDecimal,
    /** Last close vs the previous bar's close. */
    val dayChange: Ratio?,
    /** Sample standard deviation of the last 20 daily log returns, annualized with √252. */
    val volatility20: Ratio?,
    /** Last close vs the highest close of the last 20 bars (≤ 0). */
    val drawdown20: Ratio?,
    /** Last close vs the highest close of the last 250 bars (≤ 0). */
    val drawdown250: Ratio?,
    /** Mean traded value of the last 20 bars, RUB. */
    val averageTradedValue20: BigDecimal?,
) {
    companion object {
        private const val SHORT_WINDOW = 20
        private const val LONG_WINDOW = 250
        private val TRADING_DAYS = BigDecimal(252)

        fun of(bars: List<DailyBar>, splits: SplitHistory? = SplitHistory.NONE): InstrumentStats? {
            val sorted = bars.sortedBy { it.date }
            val last = sorted.lastOrNull() ?: return null
            // An unreadable history leaves single observations and turnover usable, not comparisons.
            val closes = if (splits == null) emptyList() else sorted.map { bar ->
                splits.between(bar.date, last.date)?.adjusted(bar.close) ?: bar.close
            }
            return InstrumentStats(
                lastDate = last.date,
                lastClose = last.close,
                dayChange = if (closes.size >= 2) change(closes[closes.size - 2], last.close) else null,
                volatility20 = volatility(closes.takeLast(SHORT_WINDOW + 1)),
                drawdown20 = drawdown(closes, SHORT_WINDOW),
                drawdown250 = drawdown(closes, LONG_WINDOW),
                averageTradedValue20 = averageTradedValue(sorted.takeLast(SHORT_WINDOW)),
            )
        }

        private fun change(from: BigDecimal, to: BigDecimal) = Ratio(to.divide(from, BigMath.MC) - BigDecimal.ONE)

        private fun volatility(closes: List<BigDecimal>): Ratio? {
            if (closes.size < SHORT_WINDOW + 1) return null
            val returns = closes.zipWithNext { previous, close -> BigMath.ln(close.divide(previous, BigMath.MC)) }
            val mean = returns.fold(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal(returns.size), BigMath.MC)
            val variance = returns.fold(BigDecimal.ZERO) { acc, r -> acc + (r - mean).pow(2, BigMath.MC) }
                .divide(BigDecimal(returns.size - 1), BigMath.MC)
            return Ratio(BigMath.sqrt(variance.multiply(TRADING_DAYS, BigMath.MC)))
        }

        private fun drawdown(closes: List<BigDecimal>, window: Int): Ratio? {
            if (closes.size < window) return null
            return change(closes.takeLast(window).max(), closes.last())
        }

        private fun averageTradedValue(window: List<DailyBar>): BigDecimal? {
            val values = window.mapNotNull { it.tradedValue }
            if (window.size < SHORT_WINDOW || values.size < window.size) return null
            return values.fold(BigDecimal.ZERO, BigDecimal::add).divide(BigDecimal(values.size), BigMath.MC).canonical()
        }
    }
}
