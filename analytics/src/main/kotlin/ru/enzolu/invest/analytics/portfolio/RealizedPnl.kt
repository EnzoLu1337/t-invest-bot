package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

data class RealizedPnl(val instrumentUid: InstrumentUid, val result: Money)

/** Only matched closed lots contribute to the subtotal. Never display an unavailable subtotal as zero. */
data class RealizedReport(
    val total: Money,
    val byInstrument: List<RealizedPnl>,
    val unmatched: List<InstrumentUid>,
    val missingUidCount: Int = 0,
    val candidates: Set<InstrumentUid> = emptySet(),
    val appliedActions: Int = 0,
    val unavailable: Boolean = false,
) {
    val partial: Boolean get() = unavailable || missingUidCount > 0 || unmatched.isNotEmpty()
}

/** Signed remaining payments avoid rounding a unit price at every split. Fees are separate operations. */
internal class FifoBook {
    private class Lot(val long: Boolean, var quantity: BigDecimal, var payment: BigDecimal) {
        fun take(units: BigDecimal): BigDecimal {
            val part = if (units.compareTo(quantity) == 0) payment else (payment * units).divide(quantity, BigMath.MC)
            payment -= part
            quantity -= units
            return part
        }
    }

    private val lots = ArrayDeque<Lot>()
    // All lots share an exact denominator, even when a lot represents one third of a new share.
    private var unitsPerShare = BigDecimal.ONE
    private val units: BigDecimal get() = lots.fold(BigDecimal.ZERO) { sum, lot ->
        if (lot.long) sum + lot.quantity else sum - lot.quantity
    }
    fun matches(quantity: BigDecimal) = units.compareTo(quantity * unitsPerShare) == 0
    var realized: BigDecimal? = null
        private set
    var appliedActions = 0
        private set

    /** No basis for allocating cash in lieu of fractional units. Discard the whole book on failure. */
    fun convert(event: InstrumentAction): Boolean {
        if (lots.isEmpty()) return true
        if (event.newUnits != event.oldUnits) {
            val factor = event.newUnits.toBigDecimal()
            val denominator = unitsPerShare * event.oldUnits.toBigDecimal()
            if ((units * factor).remainder(denominator).signum() != 0) return false
            lots.forEach { it.quantity *= factor }
            unitsPerShare = denominator
        }
        appliedActions++
        return true
    }

    fun trade(op: Operation): Boolean {
        val quantity = op.quantity?.takeIf { it.signum() > 0 } ?: return false
        if (lots.isEmpty()) unitsPerShare = BigDecimal.ONE
        val incoming = Lot(op.type == OperationType.BUY, quantity * unitsPerShare, op.amount.amount)
        while (incoming.quantity.signum() > 0) {
            val open = lots.firstOrNull()?.takeIf { it.long != incoming.long } ?: break
            val matched = open.quantity.min(incoming.quantity)
            realized = (realized ?: BigDecimal.ZERO) + open.take(matched) + incoming.take(matched)
            if (open.quantity.signum() == 0) lots.removeFirst()
        }
        if (incoming.quantity.signum() > 0) lots.addLast(incoming)
        return true
    }
}

/** Trade-only view for callers without a reconciliation snapshot. */
object RealizedPnlCalculator {
    private val securityTransfers = setOf(
        "OPERATION_TYPE_INPUT_SECURITIES", "OPERATION_TYPE_OUTPUT_SECURITIES",
        "OPERATION_TYPE_TRANS_IIS_BS", "OPERATION_TYPE_TRANS_BS_BS",
    )

    fun of(operations: List<Operation>, uids: Set<InstrumentUid>, currency: CurrencyCode): RealizedReport {
        val relevant = operations.filter {
            it.state == OperationState.EXECUTED && it.instrumentUid in uids &&
                (it.rawType in securityTransfers || it.isTrade() && it.amount.currency == currency)
        }
        val results = mutableListOf<RealizedPnl>()
        val unmatched = mutableListOf<InstrumentUid>()
        relevant.groupBy { it.instrumentUid!! }.forEach { (uid, ops) ->
            val book = FifoBook()
            if (ops.sortedBy { it.ts }.any { it.rawType in securityTransfers || !book.trade(it) }) unmatched += uid
            else book.realized?.let { results += RealizedPnl(uid, Money(it, currency)) }
        }
        return RealizedReport(results.map { it.result }.sum(currency), results, unmatched)
    }
}

internal fun Operation.isTrade() = type == OperationType.BUY || type == OperationType.SELL
