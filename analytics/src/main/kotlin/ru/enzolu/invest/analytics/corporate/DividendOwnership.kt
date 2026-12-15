package ru.enzolu.invest.analytics.corporate

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.analytics.portfolio.InstrumentAction
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.analytics.portfolio.canMoveShare
import ru.enzolu.invest.analytics.portfolio.replayMovements
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** Never infer an earlier balance by reversing today's position. */
internal fun Ownership.reconstruct(
    terms: CashTerms, asOf: Instant, actions: InstrumentActions, legacyFlags: SnapshotFlags? = null,
): Estimate {
    val missing = Estimate(EstimateBasis.MISSING_SNAPSHOT)
    val invalid = Estimate(EstimateBasis.INCOMPLETE)
    val cutoff = terms.lastBuy.plusDays(1).atStartOfDay(MOSCOW).toInstant()
    val history = prior.filter { it.accountId == latest.accountId && it.takenAt < latest.takenAt }.sortedBy { it.takenAt }
    val earlier = history.filter { it.tradingDate < terms.lastBuy }
    val anchor = if (legacyFlags == null) earlier.lastOrNull { it.usable(this, asOf) } else null
    if (legacyFlags != null) {
        // Replay from the first trade, never from a legacy balance. Require independent corroboration.
        val priorHolding = history.lastOrNull { it.tradingDate <= terms.lastBuy } ?: return invalid
        if (priorHolding.operationsSynced || priorHolding.positions.singleOrNull { it.instrumentUid == uid }
                ?.quantity?.signum() != 1 || history.distinctBy { it.tradingDate }.size != history.size) return invalid
        for (snapshot in history) {
            if (snapshot.takenAt.moscowDate() != snapshot.tradingDate ||
                !snapshot.operationsSynced && snapshot.takenAt >= legacyFlags.operations ||
                (!snapshot.totalValueObserved || !snapshot.cashObserved) && snapshot.takenAt >= legacyFlags.presence
            ) return invalid
            val report = PortfolioConsistency.check(snapshot, known)
            if (!report.ok || !report.totalChecked) return invalid
        }
    } else if (anchor == null && earlier.isNotEmpty()) return invalid
    if (anchor == null && !fullLedger) return missing
    if (latest.takenAt < cutoff || !latest.usable(this, asOf)) return invalid

    // Only the UID active at cutoff may identify this distribution. Other UIDs participate in replay only.
    val chain = actions.chainFor(uid)
    fun activeAt(at: Instant) = chain.lastOrNull { it.effectiveAt <= at }?.to ?: chain.firstOrNull()?.from ?: uid
    if (activeAt(cutoff.minusNanos(1)) != uid) return invalid
    val members = (chain.map { it.from } + chain.map { it.to } + uid).toSet()
    if (members.any { id -> known[id]?.type?.let { it != InstrumentType.SHARE } == true }) return invalid
    val start = anchor?.takenAt ?: Instant.MIN
    val events = chain.filter { it.effectiveAt > start && it.effectiveAt <= latest.takenAt }
    val movements = operations.filter { op ->
        op.accountId == latest.accountId && op.ts > start && op.ts <= latest.takenAt &&
            (op.instrumentUid == null || op.instrumentUid in members) && op.canMoveShare(op.instrumentUid ?: uid)
    }.sortedBy { it.ts }
    if (movements.any { it.ts.moscowDate() == terms.lastBuy }) return Estimate(EstimateBasis.MOVEMENT)
    if (movements.any { it.instrumentUid == null || it.instrumentKind != null && it.instrumentKind != "INSTRUMENT_TYPE_SHARE" }) return invalid
    if (anchor == null && movements.firstOrNull()?.let { it.type == OperationType.BUY && it.ts < cutoff } != true) return missing

    var active = activeAt(start)
    fun observed(snapshot: PortfolioSnapshot): BigDecimal? {
        val holdings = snapshot.positions.filter { it.instrumentUid in members }
        if (holdings.isEmpty()) return BigDecimal.ZERO
        return holdings.singleOrNull()?.takeIf { it.instrumentUid == active }?.quantity?.takeIf { it.wholeNonnegative() }
    }
    var pieces = if (anchor == null) BigDecimal.ZERO else observed(anchor) ?: return invalid
    var atCutoff: BigDecimal? = null
    val checkpoints = history.filter { it.takenAt > start && (legacyFlags != null || it.usable(this, asOf)) } + latest
    var next = 0
    // A snapshot includes movements at its instant. The next Moscow midnight is exclusive for last buy.
    fun before(at: Instant): Boolean {
        if (at >= cutoff && atCutoff == null) atCutoff = pieces
        while (next < checkpoints.size && checkpoints[next].takenAt < at) {
            if (observed(checkpoints[next++])?.compareTo(pieces) != 0) return false
        }
        return true
    }
    val valid = replayMovements(active, events, movements, convert = { event ->
        if (!before(event.effectiveAt)) return invalid
        val (converted, remainder) = (pieces * event.newUnits.toBigDecimal()).divideAndRemainder(event.oldUnits.toBigDecimal())
        pieces = converted
        active = event.to
        remainder.signum() == 0
    }, trade = { op ->
        val units = op.quantity ?: return invalid
        if (!before(op.ts) || !units.wholeNonnegative() || units.signum() == 0) return invalid
        pieces = if (op.type == OperationType.BUY) pieces + units else pieces - units
        pieces.signum() >= 0
    })
    if (!valid || !before(Instant.MAX)) return invalid
    val held = atCutoff?.takeIf { it.signum() > 0 } ?: return missing
    return Estimate(if (anchor == null) EstimateBasis.LEDGER_ONLY else EstimateBasis.RECONSTRUCTED,
        terms.amount * held, held, cutoff = terms.lastBuy, anchorAt = anchor?.takenAt, reconciledAt = latest.takenAt)
}

private fun PortfolioSnapshot.usable(ledger: Ownership, asOf: Instant) = operationsSynced && reliableAt(ledger, asOf)
private fun BigDecimal.wholeNonnegative() = signum() >= 0 && stripTrailingZeros().scale() <= 0

private fun InstrumentActions.chainFor(uid: InstrumentUid): List<InstrumentAction> {
    var root = uid
    for (event in ordered.asReversed()) if (event.to == root) root = event.from
    return ordered.filter { event -> (event.from == root).also { if (it) root = event.to } }
}
