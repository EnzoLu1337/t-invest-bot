package ru.enzolu.invest.digest.analysis

import ru.enzolu.invest.analytics.portfolio.OperationLedger
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** Corroborate stored amounts, never synthesize totals, accruals or successful fetches. */
internal fun SnapshotFlags.reconciles(start: PortfolioSnapshot, end: PortfolioSnapshot, interval: List<Operation>): Boolean {
    if (!end.operationsSynced && end.takenAt >= operations) return false
    if (!corroborated(start) || !corroborated(end)) return false
    if (start.positions.size != end.positions.size) return false
    val held = end.positions.associateBy { it.instrumentUid }
    if (start.positions.any { old -> held[old.instrumentUid]?.quantity?.compareTo(old.quantity) != 0 }) return false

    var cash = start.cash
    for (op in interval) {
        if (op.amount.currency != cash.currency || (!OperationLedger.isExternal(op) && op.type !in CASH_ONLY)) return false
        cash += op.amount
    }
    return cash == end.cash
}

private val CASH_ONLY = setOf(OperationType.DIVIDEND, OperationType.COUPON, OperationType.BROKER_FEE, OperationType.TAX)

private fun SnapshotFlags.corroborated(point: PortfolioSnapshot): Boolean = with(point) {
    if (!totalValueObserved || !cashObserved) {
        if (takenAt >= presence || totalValueObserved || cashObserved || operationsSynced || cash.isZero()) return false
    }
    if (totalValue.amount.signum() <= 0 || cash.currency != totalValue.currency ||
        positions.distinctBy { it.instrumentUid }.size != positions.size) return false
    var subtotal = cash
    for (position in positions) {
        val price = position.currentPrice ?: return false
        if (price.currency != cash.currency || price.amount.signum() <= 0 || position.quantity.signum() <= 0 ||
            price * position.quantity != position.marketValue) return false
        subtotal += position.marketValue
        // Only check the residual against available components. A match does not prove a missing NKD was zero.
        position.accruedInterest?.let {
            if (it.currency != cash.currency) return false
            subtotal += it
        }
    }
    subtotal == totalValue
}
