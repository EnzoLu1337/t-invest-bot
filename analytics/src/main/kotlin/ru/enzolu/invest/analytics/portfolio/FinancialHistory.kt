package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.corporate.DIVIDEND_TRANSFER
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.moscowDate

private const val MARGIN = "OPERATION_TYPE_MARGIN_FEE"
private const val SERVICE = "OPERATION_TYPE_SERVICE_FEE"
private fun Operation.isPayoutOrCost() = rawType != DIVIDEND_TRANSFER && when (type) {
    OperationType.DIVIDEND, OperationType.COUPON, OperationType.TAX, OperationType.BROKER_FEE -> true
    OperationType.OTHER -> rawType == MARGIN || rawType == SERVICE
    else -> false
}

/** A cash subtotal, not the tax liability for this period. Keep returns and reversals signed. */
class IncomeCash(val currency: CurrencyCode, val rows: List<Operation>) {
    private val summary = OperationLedger.summarize(rows, currency)
    val dividends = summary.dividends
    val coupons = summary.coupons
    val payouts = dividends + coupons
    val taxes = rows.filter { it.type == OperationType.TAX }
    val withheld = taxes.filter { it.amount.isNegative() }.map { it.amount }.sum(currency)
    val refunded = summary.taxes - withheld
    val broker = summary.fees
    val margin = rows.filter { it.rawType == MARGIN }.map { it.amount }.sum(currency)
    val service = rows.filter { it.rawType == SERVICE }.map { it.amount }.sum(currency)
    val fees = broker + margin + service
    val net = payouts + withheld + refunded + fees
}

private fun List<Operation>.cashByCurrency() = groupBy { it.amount.currency }.mapValues { (c, rows) -> IncomeCash(c, rows) }

enum class ResultGap {
    HISTORY, QUOTE, QUOTE_MISSING, QUOTE_STALE, SNAPSHOT, INSTRUMENT, CURRENCY, ACTIONS, MOVEMENT,
}

data class SecurityResult(
    val uid: InstrumentUid,
    val currency: CurrencyCode,
    val cash: IncomeCash,
    val quantity: BigDecimal? = null,
    val opening: Money? = null,
    val closing: Money? = null,
    val realized: Money? = null,
    val unrealizedChange: Money? = null,
    val basis: Money? = null,
    val net: Money? = null,
    val average: Money? = null,
    val price: Money? = null,
    val gap: ResultGap? = null,
)

class FinancialPeriod(
    val cash: Map<CurrencyCode, IncomeCash>,
    val unassigned: Map<CurrencyCode, IncomeCash>,
    val securities: List<SecurityResult>,
    val accountValue: Money?,
    val gap: ResultGap?,
    val currencies: Set<CurrencyCode>,
    val openingAt: java.time.Instant?,
    val closingAt: java.time.Instant?,
) {
    fun total(currency: CurrencyCode): Money? {
        if (gap != null || currency !in currencies) return null
        val rows = securities.filter { it.currency == currency }
        if (rows.any { it.net == null }) return null
        return rows.mapNotNull { it.net }.sum(currency) + (unassigned[currency]?.net ?: Money.zero(currency))
    }
}

/** Build once per account. Every slice uses the same operation cutoff, action set and quote history. */
class FinancialHistory(
    private val latest: PortfolioSnapshot,
    prior: List<PortfolioSnapshot>,
    operations: List<Operation>,
    known: Map<InstrumentUid, Instrument>,
    actions: InstrumentActions?,
    bars: Map<InstrumentUid, List<DailyBar>>,
    sessions: Set<LocalDate>,
    recoveredMarks: List<PortfolioSnapshot> = emptyList(),
) {
    private val base = latest.totalValue.currency
    private val ops = operations.filter {
        it.accountId == latest.accountId && it.state == OperationState.EXECUTED && it.ts <= latest.takenAt
    }.sortedBy { it.ts }
    val firstDay = ops.firstOrNull()?.ts?.moscowDate() ?: latest.tradingDate
    private val trades = ops.filter { it.isTrade() }.groupBy { it.brokerOpId }
    private val terminal = mutableMapOf<InstrumentUid, InstrumentUid>()
    private fun end(uid: InstrumentUid) = terminal[uid] ?: uid
    private val snapshotGap = when {
        !latest.operationsSynced || latest.takenAt.moscowDate() != latest.tradingDate -> ResultGap.SNAPSHOT
        actions == null -> ResultGap.ACTIONS
        else -> null
    }
    private val checked = PortfolioConsistency.check(latest, known).let { it.ok && it.totalChecked } &&
        latest.cashObserved && latest.totalValueObserved
    private val series: List<SecurityHistory>
    private val byDay = ops.groupBy { it.ts.moscowDate() }.toSortedMap()
    private val unknown = ops.filter { it.type == OperationType.OTHER && !it.isPayoutOrCost() &&
        !OperationLedger.isExternal(it) && it.rawType != DIVIDEND_TRANSFER || it.isTrade() && it.instrumentUid == null ||
        it.type in setOf(OperationType.AMORTIZATION, OperationType.REPAYMENT) && it.instrumentUid == null }
    private val cashRows: Map<InstrumentUid?, List<Operation>>
    private val marks: Map<LocalDate, PortfolioSnapshot>

    init {
        val changes = actions?.ordered.orEmpty().filter { it.effectiveAt <= latest.takenAt }
        for (change in changes.asReversed()) terminal[change.from] = end(change.to)
        cashRows = ops.filter { it.isPayoutOrCost() }.groupBy { attributedUid(it)?.let(::end) }
        val movements = ops.filter { it.isInstrumentMovement() || it.type == OperationType.AMORTIZATION || it.type == OperationType.REPAYMENT }
            .filter { it.instrumentUid != null }.groupBy { end(it.instrumentUid!!) }
        val checkpoints = prior.filter { it.accountId == latest.accountId && it.takenAt < latest.takenAt && it.operationsSynced &&
            it.cashObserved && it.totalValueObserved && it.takenAt.moscowDate() == it.tradingDate &&
            PortfolioConsistency.check(it, known).let { report -> report.ok && report.totalChecked } } + latest
        // Do not discard same-day activity by treating an intraday observation as a close.
        val recovered = recoveredMarks.filter { it.accountId == latest.accountId && it.takenAt < latest.takenAt &&
            it.takenAt.moscowDate() == it.tradingDate && PortfolioConsistency.check(it, known).let { report -> report.ok && report.totalChecked } }
        marks = (checkpoints + recovered).groupBy { it.tradingDate }.mapNotNull { (day, points) ->
            val point = points.singleOrNull() ?: return@mapNotNull null
            if (byDay[day].orEmpty().any { it.ts > point.takenAt } ||
                changes.any { it.effectiveAt.moscowDate() == day && it.effectiveAt > point.takenAt }) null else day to point
        }.toMap()
        val instruments = checkpoints.flatMap { it.positions }.map { end(it.instrumentUid) }
        val dates = java.util.TreeSet(sessions)
        val lastUnknown = unknown.filter { it.instrumentUid == null && (it.isInstrumentMovement() || it.type != OperationType.OTHER) }
            .maxOfOrNull { it.ts.moscowDate() }
        series = (movements.keys + instruments + cashRows.keys.filterNotNull()).map { uid ->
            SecurityHistory(uid, changes.filter { end(it.from) == uid }, movements[uid].orEmpty(), checkpoints,
                known, bars, dates, snapshotGap, checked, lastUnknown, marks)
        }
    }

    private fun attributedUid(op: Operation): InstrumentUid? {
        val uid = op.instrumentUid ?: return null
        return when (op.type) {
            OperationType.COUPON, OperationType.DIVIDEND -> uid
            OperationType.TAX -> uid.takeIf { op.rawType in instrumentTaxes }
            OperationType.BROKER_FEE -> {
                val parent = op.parentBrokerOpId?.takeIf { it.isNotBlank() }?.let { trades[it]?.singleOrNull() }
                uid.takeIf { parent?.instrumentUid == uid && parent.amount.currency == op.amount.currency }
            }
            else -> null
        }
    }

    fun period(from: LocalDate, through: LocalDate): FinancialPeriod {
        require(from <= through && through <= latest.tradingDate)
        val range = from..through
        val flows = byDay.subMap(from, through.plusDays(1)).values.flatten()
        val cash = flows.filter { it.isPayoutOrCost() }.cashByCurrency()
        val unassigned = cashRows[null].orEmpty().filter { it.ts.moscowDate() in range }.cashByCurrency()
        val rows = series.flatMap { history ->
            val payouts = cashRows[history.uid].orEmpty().filter { it.ts.moscowDate() in range }.cashByCurrency()
            history.results(from, through, payouts, base)
        }
        val opening = marks[from.minusDays(1)]
        val closing = marks[through]
        val cashMismatch = opening != null && closing != null && (opening.cash.currency != base || closing.cash.currency != base ||
            flows.any { it.amount.currency != base } || opening.cash + flows.map { it.amount }.sum(base) != closing.cash)
        val gap = snapshotGap ?: when {
            cashMismatch -> ResultGap.SNAPSHOT
            through < firstDay && opening == null -> ResultGap.HISTORY
            unknown.any { it.ts.moscowDate() in range } -> ResultGap.MOVEMENT
            !checked -> ResultGap.SNAPSHOT
            else -> null
        }
        val value = when {
            !checked || snapshotGap != null -> null
            closing != null -> closing.totalValue
            through < firstDay -> null
            rows.any { it.closing == null || it.currency != base } || unknown.any { it.ts.moscowDate() > through } -> null
            else -> {
                val subsequent = byDay.tailMap(through.plusDays(1)).values.flatten()
                if (subsequent.any { it.amount.currency != base || it.rawType == DIVIDEND_TRANSFER }) null
                else latest.cash - subsequent.map { it.amount }.sum(base) + rows.mapNotNull { it.closing }.sum(base)
            }
        }
        return FinancialPeriod(cash, unassigned, rows, value, gap, cash.keys + rows.map { it.currency } + base,
            opening?.takenAt, closing?.takenAt)
    }

    private companion object {
        val instrumentTaxes = setOf("OPERATION_TYPE_DIVIDEND_TAX", "OPERATION_TYPE_DIVIDEND_TAX_PROGRESSIVE",
            "OPERATION_TYPE_BOND_TAX", "OPERATION_TYPE_BOND_TAX_PROGRESSIVE", "OPERATION_TYPE_TAX_CORRECTION_COUPON")
    }
}
