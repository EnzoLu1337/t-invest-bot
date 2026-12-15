package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** A verified, instrument-wide change of units, not an account transfer or a venue alias. */
data class InstrumentAction(
    val from: InstrumentUid,
    val to: InstrumentUid,
    val effectiveAt: Instant,
    val newUnits: Int,
    val oldUnits: Int,
    val source: String,
) {
    init {
        require(newUnits > 0 && oldUnits > 0 && source.isNotBlank())
        require(from != to || newUnits != oldUnits)
    }
}

class InstrumentActions(actions: List<InstrumentAction>) {
    internal val ordered = actions.sortedBy { it.effectiveAt }

    init {
        val retired = mutableSetOf<InstrumentUid>()
        val last = mutableMapOf<InstrumentUid, Instant>()
        for (event in ordered) {
            require(event.from !in retired && last[event.from] != event.effectiveAt)
            if (event.from != event.to) {
                require(event.to !in last)
                retired += event.from
            }
            last[event.from] = event.effectiveAt
            last[event.to] = event.effectiveAt
        }
    }

    val uids = ordered.flatMap { listOf(it.from, it.to) }.toSet()

    fun splits(uid: InstrumentUid, through: Instant = Instant.MAX) = SplitHistory(
        ordered.filter { it.from == uid && it.to == uid && it.effectiveAt <= through },
    )
}

object InstrumentHistory {
    fun reconcile(
        snapshot: PortfolioSnapshot,
        operations: List<Operation>,
        known: Map<InstrumentUid, InstrumentType>,
        actions: InstrumentActions? = InstrumentActions(emptyList()),
        isins: Map<InstrumentUid, String> = emptyMap(),
    ): RealizedReport {
        val currency = snapshot.totalValue.currency
        val unavailable = RealizedReport(Money.zero(currency), emptyList(), emptyList(), unavailable = true)
        if (!snapshot.operationsSynced || actions == null) return unavailable
        val movements = operations.filter {
            it.accountId == snapshot.accountId && it.ts <= snapshot.takenAt && it.isInstrumentMovement()
        }
        val missing = movements.count { it.instrumentUid == null && it.instrumentKind !in outsideScope }
        val events = actions.ordered.takeWhile { it.effectiveAt <= snapshot.takenAt }
        // Map each chronological chain to its terminal UID for grouping only. Replay still checks the exact UID.
        val terminal = mutableMapOf<InstrumentUid, InstrumentUid>()
        fun end(uid: InstrumentUid) = terminal[uid] ?: uid
        for (event in events.asReversed()) terminal[event.from] = end(event.to)
        val byEnd = events.groupBy { end(it.from) }
        val trades = movements.filter { it.instrumentUid != null }.groupBy { end(it.instrumentUid!!) }
        val holdings = snapshot.positions.filter { it.quantity.signum() != 0 }.groupBy { end(it.instrumentUid) }
        val unmatched = mutableListOf<InstrumentUid>()
        val results = mutableListOf<RealizedPnl>()
        var applied = 0
        for (uid in trades.keys + holdings.keys) {
            val chain = byEnd[uid].orEmpty()
            val ops = trades[uid].orEmpty().sortedBy { it.ts }
            val positions = holdings[uid].orEmpty()
            val types = (chain.map { it.from } + uid).mapNotNull(known::get).map { "INSTRUMENT_TYPE_$it" }.toSet() +
                ops.mapNotNull { it.instrumentKind }
            if (types.singleOrNull() in outsideScope) continue
            val book = FifoBook()
            val invalid = types.singleOrNull() !in eligible || positions.size > 1 || positions.any { it.instrumentUid != uid } ||
                ops.any { it.amount.currency != currency } || !replayMovements(uid, chain, ops, book::convert) { op ->
                    op.amount.amount.signum() == (if (op.type == OperationType.BUY) -1 else 1) && book.trade(op)
                } ||
                !book.matches(positions.singleOrNull()?.quantity ?: BigDecimal.ZERO)
            if (invalid) {
                unmatched += uid
                continue
            }
            applied += book.appliedActions
            book.realized?.let { results += RealizedPnl(uid, Money(it, currency)) }
        }
        val candidates = candidates(movements, isins, terminal).filterTo(mutableSetOf()) { it in unmatched }
        return RealizedReport(results.map { it.result }.sum(currency), results, unmatched, missing, candidates, applied)
    }

    private val eligible = setOf("INSTRUMENT_TYPE_SHARE", "INSTRUMENT_TYPE_ETF")

    /** Matching evidence only flags an investigation. It never authorizes moving a lot. */
    private fun candidates(
        movements: List<Operation>, isins: Map<InstrumentUid, String>, terminal: Map<InstrumentUid, InstrumentUid>,
    ): Set<InstrumentUid> {
        val groups = mutableMapOf<Pair<String, String>, MutableSet<InstrumentUid>>()
        fun add(field: String, key: String?, uid: InstrumentUid) {
            if (!key.isNullOrBlank()) groups.getOrPut(field to key) { mutableSetOf() } += terminal[uid] ?: uid
        }
        isins.forEach { (uid, isin) -> add("isin", isin, uid) }
        for (op in movements) {
            val uid = op.instrumentUid ?: continue
            add("position", op.positionUid, uid)
            add("asset", op.assetUid, uid)
            add("figi", op.figi, uid)
        }
        return groups.values.filter { it.size > 1 }.flatten().toSet()
    }
}
