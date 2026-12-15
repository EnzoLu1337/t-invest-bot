package ru.enzolu.invest.digest.corporate

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.analytics.portfolio.canMoveShare
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.supportsShareCalendar
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

data class CalendarAccount(
    val ref: String,
    val current: AccountSync?,
    val history: List<PortfolioSnapshot>,
    val operations: List<Operation>,
    val known: Map<InstrumentUid, Instrument>,
    val label: String = current?.account?.name ?: ref,
) {
    fun snapshotCoverage(asOf: Instant): CalendarSnapshotCoverage {
        val sync = current ?: return CalendarSnapshotCoverage.MISSING
        val snapshot = sync.snapshot
        val today = asOf.moscowDate()
        return when {
            snapshot.takenAt > asOf || snapshot.tradingDate > today -> CalendarSnapshotCoverage.MISSING
            snapshot.tradingDate < today -> CalendarSnapshotCoverage.STALE
            snapshot.takenAt.moscowDate() != today || !snapshot.operationsSynced ||
                !snapshot.cashObserved || !snapshot.totalValueObserved || !sync.consistency.ok -> CalendarSnapshotCoverage.PARTIAL
            else -> CalendarSnapshotCoverage.FRESH
        }
    }
}

enum class CalendarSnapshotCoverage { MISSING, STALE, PARTIAL, FRESH }
enum class CalendarExclusion { UNRESOLVED, UNSUPPORTED, SHORT }
enum class CorporateCoverage { UNCHECKED, FAILED, STALE, PARTIAL, AMBIGUOUS, EMPTY, FRESH }

/** Use [EventHistory.latest] for the check time and [EventHistory.fresh] for individual dates. */
fun EventHistory.coverage(required: EventWindow): CorporateCoverage =
    coverage(required, calendarDiagnostics(required, reference).isNotEmpty())

internal fun EventHistory.coverage(required: EventWindow, hasDiagnostics: Boolean): CorporateCoverage {
    val check = latest ?: return CorporateCoverage.UNCHECKED
    return when {
        check.failure != null -> CorporateCoverage.FAILED
        !fresh(check.window.from) -> CorporateCoverage.STALE
        !check.window.covers(required) -> CorporateCoverage.PARTIAL
        hasDiagnostics -> CorporateCoverage.AMBIGUOUS
        check.rows.orEmpty().none { it.day in required } -> CorporateCoverage.EMPTY
        else -> CorporateCoverage.FRESH
    }
}

class CalendarAccountSelection internal constructor(
    val account: CalendarAccount,
    val windows: Map<CorporateKey, EventWindow>,
    val excluded: Map<InstrumentUid, CalendarExclusion>,
    private val today: LocalDate,
) {
    /** Scope a row before presenting it; the shared checked window can be wider than this account's. */
    fun includesDividend(uid: InstrumentUid, row: DividendRow): Boolean {
        val window = windows[CorporateKey(uid, CorporateKind.DIVIDEND)] ?: return false
        if (row.day !in window) return false
        if (row.day < today.minusDays(RECENT_DAYS)) {
            return row.isPending(today) && account.wasRelevant(uid, row, today)
        }
        return CorporateKey(uid, CorporateKind.REPORT) in windows || account.wasRelevant(uid, row, today)
    }

    /** A stored credit can make a recent row relevant without admitting its UID for collection. */
    internal fun includesStoredDividend(uid: InstrumentUid, row: DividendRow): Boolean =
        includesDividend(uid, row) || (row.day in EventWindow.of(today, CorporateKind.DIVIDEND) && relevantHistory(uid, row))

    /** Revisions can outlive their record window or payment tail, but still need account evidence. */
    internal fun includesDividendRevision(uid: InstrumentUid, row: DividendRow, detected: Instant): Boolean {
        if (includesStoredDividend(uid, row)) return true
        if (!supportsDividendHistory(uid)) return false
        val detectedDay = detected.moscowDate()
        val inDetectionWindow = row.day in EventWindow.of(detectedDay, CorporateKind.DIVIDEND)
        if (!inDetectionWindow && !row.isPending(detectedDay)) return false
        if (account.wasRelevant(uid, row, today)) return true
        if (!inDetectionWindow || row.day >= today.minusDays(RECENT_DAYS)) return false

        // Preserve the holder's notice, not an entitlement. Later snapshots on the detection day do not qualify.
        val snapshot = account.history.asSequence().filter { it.takenAt <= detected && it.tradingDate <= detectedDay }
            .maxByOrNull(PortfolioSnapshot::takenAt)
        return snapshot?.positions?.singleOrNull { it.instrumentUid == uid }?.quantity?.signum() == 1
    }

    /** Candidate records within the account window can compete even when sold ownership is uncertain. */
    internal fun dividendWindow(uid: InstrumentUid): EventWindow =
        windows[CorporateKey(uid, CorporateKind.DIVIDEND)] ?: EventWindow.of(today, CorporateKind.DIVIDEND)

    private fun supportsDividendHistory(uid: InstrumentUid): Boolean =
        uid !in excluded && account.known[uid]?.supportsShareCalendar() == true

    private fun relevantHistory(uid: InstrumentUid, row: DividendRow): Boolean =
        supportsDividendHistory(uid) && account.wasRelevant(uid, row, today)

    internal fun historicalDividendKeys(): Set<CorporateKey> = account.known.keys.asSequence().filter(::supportsDividendHistory)
        .map { CorporateKey(it, CorporateKind.DIVIDEND) }.toSet()
}

class CorporateSelection internal constructor(
    val accounts: List<CalendarAccountSelection>,
    val windows: Map<CorporateKey, EventWindow>,
    val checks: Map<CorporateKey, List<CorporateCheck>>,
)

/** Stored inputs only. Account refs match StoredFactSheet even when DFA accounts are removed. */
class CorporateUniverse(
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val instruments: InstrumentRepository,
) {
    /** Ledger and holdings without any dependency on corporate check storage. */
    fun load(stored: List<StoredAccount>, asOf: Instant): List<CalendarAccount> = load(accountRefs(stored), asOf, null)

    internal fun snapshotFlags() = snapshots.snapshotFlags()

    /** Read only on a report cache miss. This history must not feed collection or expand its UID set. */
    internal fun replayHistory(account: CalendarAccount, actions: InstrumentActions): CalendarAccount {
        val latest = requireNotNull(account.current).snapshot
        val earlier = snapshots.findRange(latest.accountId, LocalDate.EPOCH, latest.tradingDate.minusDays(1))
            .filter { it.accountId == latest.accountId && it.takenAt < latest.takenAt && it.tradingDate < latest.tradingDate }
        val movements = operations.findSince(latest.accountId, Instant.EPOCH)
            .filter { it.accountId == latest.accountId && it.ts <= latest.takenAt }
        val missing = (earlier.flatMap { it.positions }.map { it.instrumentUid }.toSet() + actions.uids) - account.known.keys
        val extra = if (missing.isEmpty()) emptyMap() else instruments.findByUids(missing).associateBy { it.uid }
        return account.copy(history = earlier + latest, operations = movements, known = account.known + extra)
    }

    /** Shared selection for refresh and calendar reads. A read error is not an empty result. */
    fun select(stored: List<StoredAccount>, asOf: Instant, repository: CorporateEventsRepository): CorporateSelection {
        val accounts = accountRefs(stored)
        val today = asOf.moscowDate()
        val pendingKeys = if (accounts.none { it.stored.account.id != null }) emptySet() else
            repository.pending(asOf).keys.mapTo(mutableSetOf()) { CorporateKey(it, CorporateKind.DIVIDEND) }
        val pendingChecks = repository.readChecks(pendingKeys, asOf)
        // A failed or stale observation can leave an older payment in scope, but does not make its terms fresh.
        val pending = pendingChecks.mapNotNull { (key, checks) ->
            val newestSuccess = checks.asSequence().filter { it.failure == null }.maxWithOrNull(CORPORATE_CHECK_ORDER)
            val rows = newestSuccess?.rows.orEmpty().filterIsInstance<DividendRow>().filter { it.isPending(today) }
            rows.takeIf { it.isNotEmpty() }?.let { key.uid to it }
        }.toMap()
        val firstLastBuy = pending.values.asSequence().flatten().mapNotNull { it.usableLastBuy(today) }.minOrNull()
        val selected = load(accounts, asOf, firstLastBuy).map { it.select(today, pending) }
        val windows = mutableMapOf<CorporateKey, EventWindow>()
        for (account in selected) for ((key, window) in account.windows) {
            windows.merge(key, window) { a, b -> EventWindow(minOf(a.from, b.from), maxOf(a.through, b.through)) }
        }
        val checks = pendingChecks.filterKeys { it in windows } + repository.readChecks(windows.keys - pendingKeys, asOf)
        return CorporateSelection(selected, windows, checks)
    }

    private fun load(accounts: List<AccountRef>, asOf: Instant, firstLastBuy: LocalDate?): List<CalendarAccount> {
        val today = asOf.moscowDate()
        val from = minOf(today.minusDays(HISTORY_DAYS), firstLastBuy ?: today)
        val ledgers = accounts.map { loadLedger(it, asOf, today, from, firstLastBuy) }
        val allUids = ledgers.flatMapTo(mutableSetOf()) { it.uids }
        val catalogue = if (allUids.isEmpty()) emptyMap() else instruments.findByUids(allUids).associateBy { it.uid }
        return ledgers.map { ledger ->
            val known = ledger.uids.mapNotNull { uid -> catalogue[uid]?.let { uid to it } }.toMap()
            val current = ledger.history.lastOrNull()?.let { snapshot ->
                val positions = snapshot.positions.mapNotNull { known[it.instrumentUid] }.associateBy { it.uid }
                AccountSync(ledger.ref.stored.account, snapshot, PortfolioConsistency.check(snapshot, positions), positions, 0)
            }
            CalendarAccount(ledger.ref.ref, current, ledger.history, ledger.operations, known, ledger.ref.stored.account.name)
        }
    }

    private fun loadLedger(
        ref: AccountRef,
        asOf: Instant,
        today: LocalDate,
        from: LocalDate,
        firstLastBuy: LocalDate?,
    ): Ledger {
        val accountId = ref.stored.account.id ?: return Ledger(ref, emptyList(), emptyList())
        fun PortfolioSnapshot.visible() = this.accountId == accountId && takenAt <= asOf && tradingDate <= today

        val storedLatest = ref.stored.sync?.snapshot
        val history = snapshots.findRange(accountId, from, today).filter { it.visible() }
        val usable = history + listOfNotNull(storedLatest?.takeIf { it.visible() })
        val needsPredecessor = (storedLatest != null && usable.isEmpty()) ||
            (firstLastBuy != null && usable.none { it.tradingDate <= firstLastBuy })
        // findLatest has no cutoff. Recover a predecessor if a future row hid it or a pending last-buy needs it.
        val predecessor = if (needsPredecessor && FIRST_SNAPSHOT_DATE < from) {
            snapshots.findRange(accountId, FIRST_SNAPSHOT_DATE, from.minusDays(1))
                .filter { it.visible() }.maxWithOrNull(SNAPSHOT_ORDER)
        } else null
        val retained = (usable + listOfNotNull(predecessor)).sortedWith(SNAPSHOT_ORDER).asReversed()
            .distinctBy { it.tradingDate }.asReversed()
        val operationDay = minOf(today.withDayOfYear(1), from, retained.firstOrNull()?.tradingDate ?: from)
        val operationStart = operationDay.atStartOfDay(MOSCOW).toInstant()
        val ledger = operations.findSince(accountId, operationStart).filter {
            it.accountId == accountId && it.ts in operationStart..asOf
        }
        return Ledger(ref, retained, ledger)
    }

    private data class AccountRef(val ref: String, val stored: StoredAccount)

    private data class Ledger(val ref: AccountRef, val history: List<PortfolioSnapshot>, val operations: List<Operation>) {
        val uids = history.asSequence().flatMap { it.positions.asSequence() }.map { it.instrumentUid }
            .plus(operations.asSequence().mapNotNull { it.instrumentUid }).toSet()
    }

    private fun accountRefs(stored: List<StoredAccount>): List<AccountRef> = stored
        .filter { it.account.active && it.account.kind == AccountKind.REAL }
        .sortedBy { it.account.id ?: Long.MAX_VALUE }
        .mapIndexedNotNull { index, entry ->
            AccountRef("A${index + 1}", entry).takeUnless { entry.account.brokerType == BrokerAccountType.DFA }
        }
}

internal val CORPORATE_CHECK_ORDER = compareBy(CorporateCheck::completedAt, CorporateCheck::id)

internal fun EventWindow.covers(other: EventWindow) = from <= other.from && through >= other.through

private const val RECENT_DAYS = 90L
private const val HISTORY_DAYS = 365L
private const val PAYMENT_TAIL_DAYS = 30L
private const val DIVIDEND_TRANSFER = "OPERATION_TYPE_DIVIDEND_TRANSFER"
// An effectively unbounded lower date for the fallback query; LocalDate.MIN overflows legacy JDBC dates.
private val FIRST_SNAPSHOT_DATE = LocalDate.of(1, 1, 1)
private val SNAPSHOT_ORDER = compareBy(PortfolioSnapshot::tradingDate, PortfolioSnapshot::takenAt)

private fun CorporateEventsRepository.readChecks(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>> =
    if (keys.isEmpty()) emptyMap() else history(keys, asOf)
        .filterKeys { it in keys }
        .mapValues { (key, checks) -> checks.filter { it.key == key && it.completedAt <= asOf } }
        .filterValues { it.isNotEmpty() }

private fun CalendarAccount.select(today: LocalDate, pending: Map<InstrumentUid, List<DividendRow>>): CalendarAccountSelection {
    val held = current?.snapshot?.positions.orEmpty().filter { it.quantity.signum() > 0 }.map { it.instrumentUid }.toSet()
    val currentShort = current?.snapshot?.positions.orEmpty().filter { it.quantity.signum() < 0 }.map { it.instrumentUid }.toSet()
    val recentFrom = today.minusDays(RECENT_DAYS)
    val recent = history.filter { it.tradingDate in recentFrom..today }.flatMap { it.positions }
    val recentLong = recent.filter { it.quantity.signum() > 0 }.map { it.instrumentUid }.toSet()
    val recentShort = recent.filter { it.quantity.signum() < 0 }.map { it.instrumentUid }.toSet()
    val traded = operations.asSequence().filter { it.state == OperationState.EXECUTED &&
        (it.type == OperationType.BUY || it.type == OperationType.SELL) && it.ts.moscowDate() in recentFrom..today }
        .mapNotNull { it.instrumentUid }.toSet()
    val tracked = pending.mapNotNull { (uid, rows) ->
        rows.asSequence().filter { wasRelevant(uid, it, today) }.minOfOrNull { it.day }?.let { uid to it }
    }.toMap()
    val shorts = currentShort + (recentShort - held - recentLong - tracked.keys)
    val windows = mutableMapOf<CorporateKey, EventWindow>()
    val excluded = mutableMapOf<InstrumentUid, CalendarExclusion>()
    for (uid in held + recentLong + traded + tracked.keys + shorts) {
        val instrument = known[uid]
        if (instrument?.type == InstrumentType.BOND || instrument?.type == InstrumentType.CURRENCY) continue
        when {
            uid in shorts -> excluded[uid] = CalendarExclusion.SHORT
            instrument == null -> excluded[uid] = CalendarExclusion.UNRESOLVED
            !instrument.supportsShareCalendar() -> excluded[uid] = CalendarExclusion.UNSUPPORTED
            else -> {
                val kind = CorporateKind.DIVIDEND
                windows[CorporateKey(uid, kind)] = EventWindow.of(today, kind, tracked[uid])
                if (uid in held) windows[CorporateKey(uid, CorporateKind.REPORT)] = EventWindow.of(today, CorporateKind.REPORT)
            }
        }
    }
    return CalendarAccountSelection(this, windows, excluded, today)
}

/** Evidence for displaying terms or tracking a payment, not for estimating entitlement. */
private fun CalendarAccount.wasRelevant(uid: InstrumentUid, row: DividendRow, today: LocalDate): Boolean {
    val lastBuy = row.usableLastBuy(today)
    if (lastBuy != null) {
        val prior = history.lastOrNull { it.tradingDate <= lastBuy }
        if (prior != null && prior.takenAt.moscowDate() == prior.tradingDate &&
            prior.positions.singleOrNull { it.instrumentUid == uid }?.quantity?.signum() == 1
        ) {
            if (prior.tradingDate == lastBuy) return true
            if (history.any { it.operationsSynced && it.takenAt.moscowDate() > lastBuy } && operations.none {
                    it.ts >= prior.takenAt && it.ts.moscowDate() <= lastBuy && it.canMoveShare(uid)
                }) return true
        }
    }
    val record = row.at.providerDate() ?: return false
    val payment = row.usablePayment() ?: return false
    val creditDates = maxOf(record, payment.minusDays(7))..payment.plusDays(PAYMENT_TAIL_DAYS)
    return operations.any {
        it.instrumentUid == uid && it.state == OperationState.EXECUTED && it.type == OperationType.DIVIDEND &&
            it.rawType != DIVIDEND_TRANSFER && it.amount.amount.signum() > 0 && it.ts.moscowDate() in creditDates
    }
}

private fun DividendRow.isPending(today: LocalDate): Boolean = type != "Cancelled" &&
    day in today.minusDays(HISTORY_DAYS)..today.plusDays(RECENT_DAYS) &&
    usablePayment()?.let { it >= today.minusDays(PAYMENT_TAIL_DAYS) } == true

private fun DividendRow.usableLastBuy(today: LocalDate): LocalDate? {
    val record = at.providerDate() ?: return null
    return lastBuy?.providerDate()?.takeIf { it <= record && it <= today }
}

private fun DividendRow.usablePayment(): LocalDate? {
    val record = at.providerDate() ?: return null
    return payment?.providerDate()?.takeIf { it >= record }
}

internal fun Instant.providerDate(): LocalDate? = atOffset(UTC).toLocalDate().takeIf { it == moscowDate() }
