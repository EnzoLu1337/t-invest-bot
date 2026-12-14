package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.portfolio.SplitFactor
import ru.enzolu.invest.analytics.portfolio.OperationLedger
import ru.enzolu.invest.analytics.returns.DayValue
import ru.enzolu.invest.analytics.returns.KeyRateAccrual
import ru.enzolu.invest.analytics.returns.PolicyBenchmark
import ru.enzolu.invest.analytics.returns.Twr
import ru.enzolu.invest.analytics.returns.TwrResult
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.moscowDate

data class ClosePair(val start: DailyBar, val end: DailyBar, val split: SplitFactor? = null) {
    val change = Ratio(end.close.divide(split?.adjusted(start.close) ?: start.close, BigMath.MC) - BigDecimal.ONE)
}

internal fun PositionView.sessionPair(expected: java.time.LocalDate): ClosePair? {
    if (recentBars.size != 2 || series == null) return null
    val (start, end) = recentBars
    if (end.date != expected || start.date != MarketCalendar.previousTradingDay(expected)) return null
    if (recentBars.any { it.board != series.board || it.secid != series.secid || it.unit != end.unit }) return null
    val history = splits ?: return null
    return ClosePair(start, end, history.between(start.date, end.date))
}

data class SnapshotLink(
    val start: PortfolioSnapshot,
    val end: PortfolioSnapshot,
    val operations: List<Operation>,
    val recovered: Boolean,
) {
    val transfers = operations.filter(OperationLedger::isExternal)
    val flow: Money? = if ((!end.operationsSynced && !recovered) || transfers.any { it.amount.currency != end.totalValue.currency }) null
        else transfers.map { it.amount }.sum(end.totalValue.currency)
    val change = end.totalValue - start.totalValue
    val profit = flow?.let { change - it }
    val rate = profit?.takeIf { start.totalValue.amount.signum() > 0 && !(start.totalValue + it).isNegative() }
        ?.let { Ratio.of(it, start.totalValue) }

    fun traded(uid: InstrumentUid): Boolean = recovered || !end.operationsSynced || operations.any {
        (it.instrumentUid == null || it.instrumentUid == uid) && it.type in POSITION_CHANGES
    }

    private companion object {
        val POSITION_CHANGES = setOf(OperationType.BUY, OperationType.SELL, OperationType.AMORTIZATION, OperationType.REPAYMENT)
    }
}

/** A bad interval breaks the chain, never skip across it to manufacture a longer series. */
data class SnapshotComparison(
    val links: List<SnapshotLink>,
    val twr: TwrResult?,
    val mcftr: ClosePair?,
    val rgbitr: ClosePair?,
    val rates: List<KeyRate>,
    val policyReturn: Ratio?,
) {
    val recovered = links.any { it.recovered }
    val sparse = links.any { MarketCalendar.nextTradingDay(it.start.tradingDate) < it.end.tradingDate }
    private val transfers = twr?.let { OperationLedger.summarize(links.flatMap { it.transfers }, links.last().end.totalValue.currency) }
    val deposits = transfers?.deposits
    val withdrawals = transfers?.withdrawals
    val profit = transfers?.let { links.last().end.totalValue - links.first().start.totalValue - it.deposits - it.withdrawals }

    companion object {
        fun of(current: PortfolioSnapshot, prior: List<PortfolioSnapshot>, ops: List<Operation>,
               store: MarketStore, policy: InvestmentPolicy?,
               flags: SnapshotFlags = SnapshotFlags()): SnapshotComparison? {
            if (!current.totalValueObserved || current.takenAt.moscowDate() != current.tradingDate) return null
            val executed = ops.filter { it.accountId == current.accountId && it.state == OperationState.EXECUTED && it.ts <= current.takenAt }
                .sortedBy { it.ts }.listIteratorAtEnd()
            val links = ArrayDeque<SnapshotLink>()
            var end = current
            for (start in prior.asReversed()) {
                if (start.accountId != current.accountId || start.tradingDate >= end.tradingDate ||
                    start.totalValue.currency != current.totalValue.currency ||
                    start.takenAt >= end.takenAt || start.takenAt.moscowDate() != start.tradingDate) break
                val interval = mutableListOf<Operation>()
                while (executed.hasPrevious()) {
                    val op = executed.previous()
                    if (op.ts <= start.takenAt) {
                        executed.next()
                        break
                    }
                    interval += op
                }
                val needsRecovery = !start.totalValueObserved || !end.totalValueObserved || !end.operationsSynced
                val recovered = needsRecovery && current.operationsSynced && current.cashObserved &&
                    flags.reconciles(start, end, interval)
                if (needsRecovery && !recovered && (!start.totalValueObserved || links.isNotEmpty())) break
                val link = SnapshotLink(start, end, interval, recovered)
                if (link.rate == null) {
                    if (links.isEmpty()) links.addFirst(link)
                    break
                }
                links.addFirst(link)
                end = start
            }
            val first = links.firstOrNull()?.start ?: return null
            val days = listOf(DayValue(first.tradingDate, first.totalValue.amount, BigDecimal.ZERO)) + links.mapNotNull {
                val flow = it.flow ?: return@mapNotNull null
                DayValue(it.end.tradingDate, it.end.totalValue.amount, flow.amount)
            }
            val twr = if (links.last().rate == null) null else Twr.of(days)
            val from = MarketCalendar.expectedCloseDate(first.takenAt)
            val to = MarketCalendar.expectedCloseDate(current.takenAt)
            fun pair(code: String): ClosePair? {
                if (twr == null || current.totalValue.currency != CurrencyCode.RUB || from >= to) return null
                val series = MarketDataSync.INDICES.single { it.secid == code }
                val bars = store.bars.findRange(code, series.board, from, to).filter { it.unit == QuoteUnit.POINTS && it.close.signum() > 0 }
                return ClosePair(bars.singleOrNull { it.date == from } ?: return null,
                    bars.singleOrNull { it.date == to } ?: return null)
            }
            val mcftr = pair("MCFTR")
            val rgbitr = if (mcftr != null && policy != null) pair("RGBITR") else null
            val rates = if (rgbitr == null) emptyList() else store.keyRates
                .findRange(first.tradingDate.minusDays(10), current.tradingDate.minusDays(1)).sortedBy { it.date }
            val benchmark = if (policy == null || rgbitr == null || rates.isEmpty() ||
                rates.last().date < current.tradingDate.minusDays(10) ||
                rates.zipWithNext().any { (a, b) -> b.date > a.date.plusDays(10) }) null else
                PolicyBenchmark.of(policy.strategic.allocation, mcftr?.change, rgbitr.change,
                    KeyRateAccrual.of(rates, first.tradingDate, current.tradingDate))
            return SnapshotComparison(links, twr, mcftr, rgbitr, rates, benchmark)
        }

        private fun List<Operation>.listIteratorAtEnd() = listIterator(size)
    }
}
