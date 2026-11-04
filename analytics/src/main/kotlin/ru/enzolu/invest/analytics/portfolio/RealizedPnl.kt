package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.math.MathContext
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

data class RealizedPnl(val instrumentUid: InstrumentUid, val result: Money)

/** Realized trade results; instruments with a trade that lacks a positive quantity are [unmatched]. */
data class RealizedReport(val total: Money, val byInstrument: List<RealizedPnl>, val unmatched: List<InstrumentUid>)

/**
 * FIFO over EXECUTED BUY and SELL of the given instruments, long and short alike: a trade first closes the open lots
 * of the other side, oldest first, and opens a lot with the rest, so a sale beyond the long lots opens a short lot and
 * a purchase beyond the short lots opens a long one. The result of a closed quantity is its sale proceeds minus its
 * purchase cost. Costs and proceeds are trade payments, so commissions (separate BROKER_FEE operations) are not
 * included. Instruments without a closed lot are omitted.
 */
object RealizedPnlCalculator {

    /** Open [quantity] that was bought ([long]) or sold short, at [unitPayment]: the signed trade payment per unit. */
    private class Lot(val long: Boolean, var quantity: BigDecimal, val unitPayment: BigDecimal)

    private class Fifo(val realized: BigDecimal, val closed: Boolean)

    fun of(operations: List<Operation>, uids: Set<InstrumentUid>, currency: CurrencyCode): RealizedReport {
        val trades = operations.filter {
            it.state == OperationState.EXECUTED && (it.type == OperationType.BUY || it.type == OperationType.SELL) &&
                it.instrumentUid in uids && it.amount.currency == currency
        }
        val results = mutableListOf<RealizedPnl>()
        val unmatched = mutableListOf<InstrumentUid>()
        trades.groupBy { it.instrumentUid!! }.forEach { (uid, ops) ->
            val fifo = fifo(ops.sortedBy { it.ts })
            when {
                fifo == null -> unmatched += uid
                fifo.closed -> results += RealizedPnl(uid, Money(fifo.realized, currency))
            }
        }
        return RealizedReport(results.map { it.result }.sum(currency), results, unmatched)
    }

    /**
     * Null when a trade has no positive quantity. Open lots are all on one side: a trade adds a lot only after it has
     * closed every lot of the other side.
     */
    private fun fifo(trades: List<Operation>): Fifo? {
        val lots = ArrayDeque<Lot>()
        var realized = BigDecimal.ZERO
        var closed = false
        for (trade in trades) {
            val quantity = trade.quantity?.takeIf { it.signum() > 0 } ?: return null
            val buy = trade.type == OperationType.BUY
            val unitPayment = trade.amount.amount.divide(quantity, MathContext.DECIMAL128)
            var remaining = quantity
            while (remaining.signum() > 0) {
                val lot = lots.firstOrNull()?.takeIf { it.long != buy } ?: break
                val taken = remaining.min(lot.quantity)
                // Payments are signed (purchases negative), so their sum is the proceeds minus the cost.
                realized += taken * (lot.unitPayment + unitPayment)
                closed = true
                lot.quantity -= taken
                remaining -= taken
                if (lot.quantity.signum() == 0) lots.removeFirst()
            }
            if (remaining.signum() > 0) lots.addLast(Lot(buy, remaining, unitPayment))
        }
        return Fifo(realized, closed)
    }
}
