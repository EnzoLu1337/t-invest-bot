package ru.enzolu.invest.analytics.portfolio

import java.time.Instant
import ru.enzolu.invest.analytics.corporate.DIVIDEND_TRANSFER
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

internal val outsideScope = setOf(
    "INSTRUMENT_TYPE_BOND", "INSTRUMENT_TYPE_CURRENCY", "INSTRUMENT_TYPE_FUTURES", "INSTRUMENT_TYPE_OPTION",
)
private val cashOnly = setOf(
    DIVIDEND_TRANSFER, "OPERATION_TYPE_SERVICE_FEE", "OPERATION_TYPE_MARGIN_FEE", "OPERATION_TYPE_ACCRUING_VARMARGIN",
    "OPERATION_TYPE_WRITING_OFF_VARMARGIN",
)

internal fun Operation.isInstrumentMovement(): Boolean = state == OperationState.EXECUTED &&
    (isTrade() || type == OperationType.OTHER && !OperationLedger.isExternal(this) && rawType !in cashOnly)

/** A missing UID is not evidence that a potentially relevant movement belongs to a different share. */
fun Operation.canMoveShare(uid: InstrumentUid): Boolean = (instrumentUid == uid || instrumentUid == null && instrumentKind !in outsideScope) &&
    (isInstrumentMovement() || state == OperationState.EXECUTED && (type == OperationType.AMORTIZATION || type == OperationType.REPAYMENT))

/** Both FIFO and piece counts use the same ordering, active UID and identity checks. */
internal inline fun replayMovements(
    uid: InstrumentUid, chain: List<InstrumentAction>, ops: List<Operation>,
    convert: (InstrumentAction) -> Boolean, trade: (Operation) -> Boolean,
): Boolean {
    for (sameUid in ops.groupBy { it.instrumentUid }.values) {
        if (sameUid.mapNotNull { it.positionUid }.distinct().size > 1 ||
            sameUid.mapNotNull { it.assetUid }.distinct().size > 1 ||
            sameUid.mapNotNull { it.figi }.distinct().size > 1) return false
    }
    var active = chain.firstOrNull()?.from ?: uid
    var next = 0
    var previous: Instant? = null
    for (op in ops) {
        if (!op.isTrade() || op.ts == previous) return false
        previous = op.ts
        while (next < chain.size && chain[next].effectiveAt < op.ts) {
            val event = chain[next++]
            if (!convert(event)) return false
            active = event.to
        }
        if (chain.getOrNull(next)?.effectiveAt == op.ts || op.instrumentUid != active) return false
        if (!trade(op)) return false
    }
    while (next < chain.size) if (!convert(chain[next++])) return false
    return true
}
