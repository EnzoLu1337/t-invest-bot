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

/** Realized trade results; instruments whose sells exceed known buys (or lack a quantity) are [unmatched]. */
data class RealizedReport(val total: Money, val byInstrument: List<RealizedPnl>, val unmatched: List<InstrumentUid>)

/**
 * FIFO over EXECUTED BUY and SELL of the given instruments. Costs and proceeds are trade payments, so commissions
 * (separate BROKER_FEE operations) are not included. Instruments without a realized sell are omitted.
 */
object RealizedPnlCalculator {

    private class Lot(var quantity: BigDecimal, val unitCost: BigDecimal)

    private class Fifo(val realized: BigDecimal, val sold: Boolean)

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
                fifo.sold -> results += RealizedPnl(uid, Money(fifo.realized, currency))
            }
        }
        return RealizedReport(results.map { it.result }.sum(currency), results, unmatched)
    }

    /** Null when a sell exceeds the open lots or a trade has no positive quantity. */
    private fun fifo(trades: List<Operation>): Fifo? {
        val lots = ArrayDeque<Lot>()
        var realized = BigDecimal.ZERO
        var sold = false
        for (trade in trades) {
            val quantity = trade.quantity?.takeIf { it.signum() > 0 } ?: return null
            if (trade.type == OperationType.BUY) {
                lots.addLast(Lot(quantity, trade.amount.amount.negate().divide(quantity, MathContext.DECIMAL128)))
                continue
            }
            var remaining = quantity
            var cost = BigDecimal.ZERO
            while (remaining.signum() > 0) {
                val lot = lots.firstOrNull() ?: return null
                val taken = remaining.min(lot.quantity)
                cost += taken * lot.unitCost
                lot.quantity -= taken
                remaining -= taken
                if (lot.quantity.signum() == 0) lots.removeFirst()
            }
            realized += trade.amount.amount - cost
            sold = true
        }
        return Fifo(realized, sold)
    }
}
