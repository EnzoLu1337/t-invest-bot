package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.NavigableMap
import java.util.NavigableSet
import java.util.TreeMap
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** Local, long-only replay. A quote always belongs to the UID active at that boundary, not the terminal ticker. */
internal class SecurityHistory(
    val uid: InstrumentUid,
    private val chain: List<InstrumentAction>,
    private val movements: List<Operation>,
    private val checkpoints: List<PortfolioSnapshot>,
    private val known: Map<InstrumentUid, Instrument>,
    private val bars: Map<InstrumentUid, List<DailyBar>>,
    private val sessions: NavigableSet<LocalDate>,
    snapshotGap: ResultGap?,
    private val checked: Boolean,
    private val unknownDays: NavigableSet<LocalDate>,
    private val marks: Map<LocalDate, PortfolioSnapshot>,
    private val verified: NavigableMap<LocalDate, PortfolioSnapshot>,
) {
    private data class Balance(val uid: InstrumentUid, val pieces: BigDecimal, val realized: BigDecimal, val payments: BigDecimal)
    private val members = chain.map { it.from }.toSet() + uid
    private val latest = checkpoints.last()
    private val current = latest.positions.singleOrNull { it.instrumentUid == uid }
    private val security = known[uid]
    private val hasAmortization = movements.any { it.type == OperationType.AMORTIZATION }
    private val initial = Balance(chain.firstOrNull()?.from ?: uid, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO)
    private val balances = TreeMap<Instant, Balance>()
    private val quotes = members.associateWith { key -> bars[key].orEmpty().associateBy { it.date } }
    private val reconciled = replay() && checkpoints.all(::matches)
    private val issue = snapshotGap ?: when {
        security == null || security.type == InstrumentType.CURRENCY || members.any { known[it]?.type?.let { t -> t != security.type } == true } -> ResultGap.INSTRUMENT
        movements.any { it.amount.currency != security.currency } || members.any { known[it]?.currency?.let { c -> c != security.currency } == true } -> ResultGap.CURRENCY
        movements.any { it.instrumentKind != null && it.instrumentKind != "INSTRUMENT_TYPE_${security.type}" } -> ResultGap.INSTRUMENT
        !reconciled -> ResultGap.HISTORY
        else -> null
    }

    private fun replay(): Boolean {
        val book = FifoBook()
        var balance = initial
        // A full redemption closes every remaining unit. Never guess a partial disposal or
        // allocate an amortization between lots subsequently traded at different costs.
        val trades = if (movements.all { it.isTrade() }) movements else {
            if (security?.type != InstrumentType.BOND || chain.isNotEmpty() ||
                movements.any { it.amount.currency != security.currency }) return false
            val first = movements.indexOfFirst { !it.isTrade() }
            val principal = movements.drop(first)
            if (principal.last().type != OperationType.REPAYMENT || principal.last().quantity == null ||
                principal.dropLast(1).any { it.type != OperationType.AMORTIZATION } ||
                principal.any { it.amount.amount.signum() <= 0 } || movements.zipWithNext().any { (a, b) -> a.ts >= b.ts }) return false
            val prior = movements.take(first)
            val quantity = prior.fold(BigDecimal.ZERO) { sum, op ->
                val units = op.quantity ?: return false
                if (op.type == OperationType.BUY) sum + units else sum - units
            }
            if (quantity.signum() <= 0 || principal.last().quantity?.compareTo(quantity)?.let { it != 0 } == true) return false
            prior + principal.last().copy(type = OperationType.SELL, quantity = quantity,
                amount = principal.map { it.amount }.sum(security.currency))
        }
        var shortDay: LocalDate? = null
        val valid = replayMovements(uid, chain, trades, convert = { change ->
            val (quantity, fraction) = (balance.pieces * change.newUnits.toBigDecimal()).divideAndRemainder(change.oldUnits.toBigDecimal())
            if (fraction.signum() != 0 || !book.convert(change)) return false
            balance = balance.copy(uid = change.to, pieces = quantity)
            balances[change.effectiveAt] = balance
            true
        }, trade = { op ->
            val q = op.quantity ?: return false
            val buy = op.type == OperationType.BUY
            if (q.stripTrailingZeros().scale() > 0 || op.amount.amount.signum() != (if (buy) -1 else 1) || !book.trade(op)) return false
            val pieces = if (buy) balance.pieces + q else balance.pieces - q
            // Only a previously closed long followed by a sale from flat and one same-day cover.
            // FIFO allocates any excess purchase to the new long. Never mark a short overnight.
            if (shortDay != null) {
                if (!buy || pieces.signum() < 0 || op.ts.moscowDate() != shortDay) return false
                shortDay = null
            } else if (pieces.signum() < 0) {
                if (balance.pieces.signum() != 0 || balances.isEmpty() || chain.isNotEmpty() ||
                    security?.type !in setOf(InstrumentType.SHARE, InstrumentType.ETF)) return false
                shortDay = op.ts.moscowDate()
            }
            balance = Balance(balance.uid, pieces, book.realized ?: BigDecimal.ZERO, balance.payments + op.amount.amount)
            balances[op.ts] = balance
            true
        })
        return valid && shortDay == null
    }

    private fun matches(snapshot: PortfolioSnapshot): Boolean {
        val balance = balances.floorEntry(snapshot.takenAt)?.value ?: initial
        val positions = snapshot.positions.filter { it.instrumentUid in members && it.quantity.signum() != 0 }
        if (positions.isEmpty()) return balance.pieces.signum() == 0
        val observed = positions.singleOrNull() ?: return false
        return observed.instrumentUid == balance.uid && observed.quantity.compareTo(balance.pieces) == 0
    }

    private fun balance(day: LocalDate): Balance =
        balances.lowerEntry(day.plusDays(1).atStartOfDay(MOSCOW).toInstant())?.value ?: initial

    // Missing FIFO cost cancels only over an unchanged balance established on both sides.
    // Recovered marks may supply a price, never evidence of ownership.
    private fun stableBalance(from: LocalDate, through: LocalDate): Balance? {
        if (reconciled || !checked) return null
        val left = verified.lowerEntry(from)?.value ?: return null
        val right = verified.ceilingEntry(through)?.value ?: return null
        if (unknownDays.higher(left.tradingDate)?.let { it <= right.tradingDate } == true ||
            movements.any { it.ts > left.takenAt && it.ts <= right.takenAt } ||
            chain.any { it.effectiveAt > left.takenAt && it.effectiveAt <= right.takenAt }) return null
        val pieces = left.positions.singleOrNull { it.instrumentUid == uid }?.quantity ?: BigDecimal.ZERO
        if (pieces.signum() < 0) return null
        for (point in checkpoints) {
            if (point.takenAt !in left.takenAt..right.takenAt) continue
            val positions = point.positions.filter { it.instrumentUid in members }
            if (pieces.signum() == 0 && positions.isEmpty()) continue
            val position = positions.singleOrNull() ?: return null
            if (position.instrumentUid != uid || position.quantity.compareTo(pieces) != 0) return null
        }
        return Balance(uid, pieces, BigDecimal.ZERO, BigDecimal.ZERO)
    }

    fun results(from: LocalDate, through: LocalDate, cash: Map<CurrencyCode, IncomeCash>, base: CurrencyCode): List<SecurityResult> {
        val unchanged = stableBalance(from, through)
        val stable = unchanged != null
        // A later unknown operation cannot invalidate an independently checked earlier interval.
        val unknownMovement = unknownDays.ceiling(from)?.let { day ->
            day <= through || from.minusDays(1) !in verified || through !in verified
        } == true
        val start = unchanged ?: balance(from.minusDays(1))
        val finish = unchanged ?: balance(through)
        val trades = movements.filter { it.ts.moscowDate() in from..through }
        val relevant = trades.isNotEmpty() || start.pieces.signum() != 0 || finish.pieces.signum() != 0 ||
            !reconciled && !stable && (checkpoints.any { point -> point.positions.any { it.instrumentUid in members } } ||
                movements.any { it.ts.moscowDate() <= through })
        val currency = security?.currency ?: movements.firstOrNull()?.amount?.currency ?: current?.marketValue?.currency ?: base
        val currencies = if (relevant) cash.keys + currency else cash.keys
        return currencies.map { c ->
            val income = cash[c] ?: IncomeCash(c, emptyList())
            val row = SecurityResult(uid, c, income)
            when {
                !stable && unknownMovement -> row.copy(gap = ResultGap.MOVEMENT)
                issue != null && !(stable && issue == ResultGap.HISTORY) -> row.copy(gap = issue)
                c != currency -> row.copy(gap = ResultGap.CURRENCY)
                else -> {
                    val opening = mark(from.minusDays(1), start, c, stable)
                    val closing = mark(through, finish, c, stable)
                    val realized = Money(finish.realized - start.realized, c)
                    val spent = trades.filter { it.type == OperationType.BUY }.map { it.amount }.sum(c)
                    val trading = if (opening == null || closing == null) null else
                        closing - opening + Money(finish.payments - start.payments, c)
                    val avg = if (stable || finish.pieces.signum() == 0) null else
                        Money((finish.realized - finish.payments).divide(finish.pieces, BigMath.MC), c)
                    val price = if (through in marks) marks[through]?.positions?.singleOrNull { it.instrumentUid == finish.uid }
                        ?.currentPrice?.takeIf { it.currency == c && closing != null } else quote(through, finish, c)?.first
                    val quoteGap = if (trading == null) when {
                        opening == null -> quoteGap(from.minusDays(1), start, c) ?: ResultGap.QUOTE
                        closing == null -> quoteGap(through, finish, c) ?: ResultGap.QUOTE
                        else -> ResultGap.QUOTE
                    } else null
                    row.copy(quantity = finish.pieces, opening = opening, closing = closing, realized = realized,
                        unrealizedChange = trading?.minus(realized), basis = opening?.minus(spent), net = trading?.plus(income.net),
                        average = avg, price = price, gap = quoteGap)
                }
            }
        }
    }

    private fun quoteGap(day: LocalDate, balance: Balance, c: CurrencyCode): ResultGap? {
        if (balance.pieces.signum() == 0) return null
        if (hasAmortization || c != CurrencyCode.RUB) return ResultGap.QUOTE_MISSING
        val session = sessions.floor(day) ?: return ResultGap.QUOTE_MISSING
        if (session < day.minusDays(7)) return ResultGap.QUOTE_STALE
        return if (quote(day, balance, c) == null) ResultGap.QUOTE_MISSING else null
    }

    private fun mark(day: LocalDate, balance: Balance, c: CurrencyCode, stable: Boolean): Money? {
        if (balance.pieces.signum() == 0) return Money.zero(c)
        val snapshot = marks[day]
        // A prior principal payment cancels out only for unchanged holdings with observed currency values.
        if (hasAmortization && (!stable || security?.type != InstrumentType.BOND || snapshot !in checkpoints)) return null
        if (snapshot != null) {
            val position = snapshot.positions.singleOrNull { it.instrumentUid == balance.uid } ?: return null
            val price = position.currentPrice ?: return null
            if (position.quantity.compareTo(balance.pieces) != 0 || position.marketValue.currency != c || price.currency != c || price.amount.signum() <= 0 ||
                price * position.quantity != position.marketValue) return null
            val accrued = position.accruedInterest
            if (security?.type == InstrumentType.BOND && accrued == null || accrued != null && accrued.currency != c) return null
            return position.marketValue + (accrued ?: Money.zero(c))
        }
        val (clean, accrued) = quote(day, balance, c) ?: return null
        return (clean + accrued) * balance.pieces
    }

    private fun quote(day: LocalDate, balance: Balance, c: CurrencyCode): Pair<Money, Money>? {
        if (hasAmortization || balance.pieces.signum() == 0 || c != CurrencyCode.RUB) return null
        val instrument = known[balance.uid] ?: return null
        val session = sessions.floor(day) ?: return null
        val sessionStart = session.atStartOfDay(MOSCOW).toInstant()
        if (session < day.minusDays(7) || chain.any { it.effectiveAt > sessionStart && it.effectiveAt.moscowDate() <= day }) return null
        val bar = quotes[balance.uid]?.get(session) ?: return null
        if (bar.secid != instrument.ticker || bar.board != instrument.classCode || MoexMarket.ofBoard(bar.board)?.unit != bar.unit) return null
        return when (instrument.type) {
            InstrumentType.SHARE, InstrumentType.ETF -> if (bar.unit == QuoteUnit.CURRENCY) Money(bar.close, c) to Money.zero(c) else null
            InstrumentType.BOND -> {
                if (bar.unit != QuoteUnit.PERCENT_OF_NOMINAL || BondFlag.AMORTIZING in instrument.flags) return null
                val nominal = instrument.nominal?.takeIf { it.currency == c && it.amount.signum() > 0 } ?: return null
                val accrued = bar.accruedInterest ?: return null
                nominal * bar.close.movePointLeft(2) to Money(accrued, c)
            }
            else -> null
        }
    }
}
