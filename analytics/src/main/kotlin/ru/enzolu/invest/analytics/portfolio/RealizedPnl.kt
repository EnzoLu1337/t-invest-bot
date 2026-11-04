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

/**
 * Realized trade results. [unmatched] instruments are left out of [total] because FIFO cannot match their trades:
 * shares moved in or out by a securities transfer (no BUY or SELL), or a trade without a positive quantity.
 */
data class RealizedReport(val total: Money, val byInstrument: List<RealizedPnl>, val unmatched: List<InstrumentUid>)

/**
 * FIFO over EXECUTED BUY and SELL of the given instruments, long and short alike: a trade first closes the open lots
 * of the other side, oldest first, and opens a lot with the rest, so a sale beyond the long lots opens a short lot and
 * a purchase beyond the short lots opens a long one. The result of a closed quantity is its sale proceeds minus its
 * purchase cost. Costs and proceeds are trade payments, so commissions (separate BROKER_FEE operations) are not
 * included. Instruments without a closed lot are omitted; instruments with an EXECUTED securities transfer or a trade
 * without a positive quantity are unmatched.
 */
object RealizedPnlCalculator {

    /**
     * Raw T-API types that move shares in or out without a BUY or SELL (stored as OTHER): from another depository, out
     * of the account, from an IIS, between brokerage accounts. FIFO would take moved-in shares that are later sold for
     * a short sale, and moved-out shares for an open lot.
     */
    private val SECURITY_TRANSFERS = setOf(
        "OPERATION_TYPE_INPUT_SECURITIES",
        "OPERATION_TYPE_OUTPUT_SECURITIES",
        "OPERATION_TYPE_TRANS_IIS_BS",
        "OPERATION_TYPE_TRANS_BS_BS",
    )

    /** Open [quantity] that was bought ([long]) or sold short, at [unitPayment]: the signed trade payment per unit. */
    private class Lot(val long: Boolean, var quantity: BigDecimal, val unitPayment: BigDecimal)

    private class Fifo(val realized: BigDecimal, val closed: Boolean)

    fun of(operations: List<Operation>, uids: Set<InstrumentUid>, currency: CurrencyCode): RealizedReport {
        val relevant = operations.filter {
            it.state == OperationState.EXECUTED && it.instrumentUid in uids &&
                (it.isTransfer() || it.isTradeIn(currency))
        }
        val results = mutableListOf<RealizedPnl>()
        val unmatched = mutableListOf<InstrumentUid>()
        relevant.groupBy { it.instrumentUid!! }.forEach { (uid, ops) ->
            val fifo = if (ops.any { it.isTransfer() }) null else fifo(ops.sortedBy { it.ts })
            when {
                fifo == null -> unmatched += uid
                fifo.closed -> results += RealizedPnl(uid, Money(fifo.realized, currency))
            }
        }
        return RealizedReport(results.map { it.result }.sum(currency), results, unmatched)
    }

    private fun Operation.isTransfer() = rawType in SECURITY_TRANSFERS

    private fun Operation.isTradeIn(currency: CurrencyCode) =
        (type == OperationType.BUY || type == OperationType.SELL) && amount.currency == currency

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
