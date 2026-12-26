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
    HISTORY, QUOTE, QUOTE_MISSING, QUOTE_STALE, SNAPSHOT, OPERATIONS, CASH_MISMATCH, INSTRUMENT, CURRENCY, ACTIONS, MOVEMENT,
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
    val variationMargin: Map<CurrencyCode, Money> = emptyMap(),
    val unresolved: List<MovementGap> = emptyList(),
    val snapshotResult: Money? = null,
    val verifiedOpening: Boolean = false,
    val verifiedClosing: Boolean = false,
) {
    val reconciliationMismatch: Boolean = snapshotResult?.let { result ->
        componentTotal(result.currency)?.let { it != result }
    } == true

    val complete: Boolean = !reconciliationMismatch && gap == null && currencies.isNotEmpty() &&
        currencies.all { total(it) != null }

    fun knownSubtotal(currency: CurrencyCode): Money? {
        val known = securities.filter { it.currency == currency }.flatMap { listOfNotNull(it.realized, it.unrealizedChange) } +
            listOfNotNull(cash[currency]?.net, variationMargin[currency])
        return known.takeIf { it.isNotEmpty() }?.sum(currency)
    }

    fun total(currency: CurrencyCode): Money? = if (reconciliationMismatch) null else componentTotal(currency)

    private fun componentTotal(currency: CurrencyCode): Money? {
        if (gap != null || currency !in currencies) return null
        val rows = securities.filter { it.currency == currency }
        if (rows.any { it.net == null || it.gap != null }) return null
        return rows.mapNotNull { it.net }.sum(currency) + (unassigned[currency]?.net ?: Money.zero(currency)) +
            (variationMargin[currency] ?: Money.zero(currency))
    }
}

data class VerifiedInterval(val from: LocalDate, val through: LocalDate)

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
        !latest.operationsSynced -> ResultGap.OPERATIONS
        latest.takenAt.moscowDate() != latest.tradingDate -> ResultGap.SNAPSHOT
        actions == null -> ResultGap.ACTIONS
        else -> null
    }
    private val checked = PortfolioConsistency.check(latest, known).let { it.ok && it.totalChecked } &&
        latest.cashObserved && latest.totalValueObserved
    private val series: List<SecurityHistory>
    private val classified = ops.map(::PeriodMovement)
    private val byDay = classified.groupBy { it.day }.toSortedMap()
    private val unknown = classified.filter { it.gap != null }
    private val cashRows: Map<InstrumentUid?, List<Operation>>
    private val marks: Map<LocalDate, PortfolioSnapshot>
    private val verified: java.util.NavigableMap<LocalDate, PortfolioSnapshot>

    init {
        val changes = actions?.ordered.orEmpty().filter { it.effectiveAt <= latest.takenAt }
        for (change in changes.asReversed()) terminal[change.from] = end(change.to)
        cashRows = classified.filter { it.kind == MovementKind.PAYOUT_OR_COST }
            .map { it.operation }.groupBy { attributedUid(it)?.let(::end) }
        val movements = classified.filter { it.kind.movesInstrument || it.kind == MovementKind.PRINCIPAL }
            .map { it.operation }
            .filter { it.instrumentUid != null }.groupBy { end(it.instrumentUid!!) }
        val checkpoints = prior.filter { it.accountId == latest.accountId && it.takenAt < latest.takenAt && it.operationsSynced &&
            it.cashObserved && it.totalValueObserved && it.takenAt.moscowDate() == it.tradingDate &&
            PortfolioConsistency.check(it, known).let { report -> report.ok && report.totalChecked } } + latest
        // Do not discard same-day activity by treating an intraday observation as a close.
        val recovered = recoveredMarks.filter { it.accountId == latest.accountId && it.takenAt < latest.takenAt &&
            it.takenAt.moscowDate() == it.tradingDate && PortfolioConsistency.check(it, known).let { report -> report.ok && report.totalChecked } }
        marks = (checkpoints + recovered).groupBy { it.tradingDate }.mapNotNull { (day, points) ->
            val point = points.singleOrNull() ?: return@mapNotNull null
            if (byDay[day].orEmpty().any { it.operation.ts > point.takenAt } ||
                changes.any { it.effectiveAt.moscowDate() == day && it.effectiveAt > point.takenAt }) null else day to point
        }.toMap()
        val ambiguous = (prior + latest).filter { it.accountId == latest.accountId }
            .groupingBy { it.tradingDate }.eachCount().filterValues { it != 1 }.keys
        val late = operations.filter { it.accountId == latest.accountId && it.state == OperationState.EXECUTED &&
            it.ts > latest.takenAt }.map { it.ts.moscowDate() }.toSet()
        val checkedDays = checkpoints.map { it.tradingDate }.toSet() - ambiguous - late
        val instruments = checkpoints.flatMap { it.positions }.map { end(it.instrumentUid) }
        val dates = java.util.TreeSet(sessions)
        val unknownDays = unknown.filter { it.operation.instrumentUid == null }.mapTo(java.util.TreeSet()) { it.day }
        verified = java.util.TreeMap(marks.filterKeys { it in checkedDays })
        series = (movements.keys + instruments + cashRows.keys.filterNotNull()).map { uid ->
            SecurityHistory(uid, changes.filter { end(it.from) == uid }, movements[uid].orEmpty(), checkpoints,
                known, bars, dates, snapshotGap, checked, unknownDays, marks, verified)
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

    /** Prefer the latest adjacent observations. A failed cash check cannot be bypassed by spanning it. */
    fun latestVerifiedInterval(from: LocalDate, through: LocalDate): VerifiedInterval? {
        if (!checked || snapshotGap != null || from > minOf(through, latest.tradingDate)) return null
        val days = verified.subMap(from.minusDays(1), true, minOf(through, latest.tradingDate), true)
        for ((end, opening) in days.descendingKeySet().asSequence().zipWithNext()) {
            val start = opening.plusDays(1)
            val candidate = period(start, end)
            if (candidate.complete && candidate.snapshotResult != null) return VerifiedInterval(start, end)
        }
        return null
    }

    fun period(from: LocalDate, through: LocalDate): FinancialPeriod {
        require(from <= through && through <= latest.tradingDate)
        val range = from..through
        val slice = byDay.subMap(from, through.plusDays(1)).values.flatten()
        val flows = slice.map { it.operation }
        val unresolved = slice.gaps()
        val margin = slice.filter { it.kind == MovementKind.VARIATION_MARGIN }.map { it.operation.amount }
            .groupBy { it.currency }.mapValues { (currency, amounts) -> amounts.sum(currency) }
        val cash = slice.filter { it.kind == MovementKind.PAYOUT_OR_COST }.map { it.operation }.cashByCurrency()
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
            cashMismatch -> ResultGap.CASH_MISMATCH
            from < firstDay && opening == null -> ResultGap.HISTORY
            unresolved.isNotEmpty() -> ResultGap.MOVEMENT
            !checked -> ResultGap.SNAPSHOT
            else -> null
        }
        val value = when {
            !checked || snapshotGap != null -> null
            closing != null -> closing.totalValue
            through < firstDay -> null
            rows.any { it.closing == null || it.currency != base } || unknown.any { it.day > through } -> null
            else -> {
                val subsequent = byDay.tailMap(through.plusDays(1)).values.flatten().map { it.operation }
                if (subsequent.any { it.amount.currency != base || it.rawType == DIVIDEND_TRANSFER }) null
                else latest.cash - subsequent.map { it.amount }.sum(base) + rows.mapNotNull { it.closing }.sum(base)
            }
        }
        // The two observed cutoffs must delimit the whole slice. Recovered marks only value holdings.
        val verifiedOpening = from.minusDays(1) in verified
        val verifiedClosing = through in verified && (through != latest.tradingDate || checked && latest.operationsSynced)
        val measured = if (checked && latest.operationsSynced && !cashMismatch && opening != null && closing != null &&
            verifiedOpening && verifiedClosing &&
            slice.all { it.kind != MovementKind.UNKNOWN && it.kind != MovementKind.TRANSFER &&
                it.operation.ts > opening.takenAt && it.operation.ts <= closing.takenAt }) {
            val transfers = slice.filter { it.kind == MovementKind.EXTERNAL }.map { it.operation.amount }.sum(base)
            snapshotResult(opening.totalValue, closing.totalValue, transfers)
        } else null
        val currencies = cash.keys + rows.map { it.currency } + margin.keys + unresolved.map { it.currency } + base
        return FinancialPeriod(cash, unassigned, rows, value, gap, currencies,
            opening?.takenAt, closing?.takenAt, margin, unresolved, measured, verifiedOpening, verifiedClosing)
    }

    private companion object {
        val instrumentTaxes = setOf("OPERATION_TYPE_DIVIDEND_TAX", "OPERATION_TYPE_DIVIDEND_TAX_PROGRESSIVE",
            "OPERATION_TYPE_BOND_TAX", "OPERATION_TYPE_BOND_TAX_PROGRESSIVE", "OPERATION_TYPE_TAX_CORRECTION_COUPON")
    }
}
