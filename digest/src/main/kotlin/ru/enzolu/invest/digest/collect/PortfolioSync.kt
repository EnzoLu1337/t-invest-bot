package ru.enzolu.invest.digest.collect

import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** Result of syncing (or reading back) one account. */
data class AccountSync(
    val account: Account,
    val snapshot: PortfolioSnapshot,
    val consistency: ConsistencyReport,
    /** Catalogue entries of the snapshot's positions that could be resolved. */
    val instruments: Map<InstrumentUid, Instrument>,
    val savedOperations: Int,
)

data class StoredAccount(val account: Account, val sync: AccountSync?)

/**
 * Spec §8.1 for T-Invest data: accounts, portfolio snapshot, operations, instruments, consistency check.
 * The snapshot and operations are persisted before instruments are resolved, so later failures do not lose them.
 * Syncs are serialized: repository upserts of accounts and instruments assume a single writer.
 */
class PortfolioSync(
    private val broker: BrokerPort,
    private val accounts: AccountRepository,
    private val instruments: InstrumentRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val clock: Clock,
) {
    private val lock = ReentrantLock()

    /** Syncs every open broker account; throws [BrokerException] when T-Invest is unavailable. */
    fun syncAll(): List<AccountSync> = lock.withLock {
        val now = clock.instant()
        val remote = broker.accounts()
        deactivateMissing(remote)
        remote.map { syncAccount(it, now) }
    }

    /** Latest stored snapshot of every active account, without calling the broker. */
    fun latestStored(): List<AccountSync> = storedAccounts().mapNotNull(StoredAccount::sync)

    /** Active accounts paired with their latest stored snapshot when available, without calling the broker. */
    fun storedAccounts(): List<StoredAccount> = accounts.findAllActive().map { account ->
        val snapshot = snapshots.findLatest(account.persistedId())
        if (snapshot == null) {
            StoredAccount(account, null)
        } else {
            val known = instruments.findByUids(snapshot.positions.map { it.instrumentUid }).associateBy { it.uid }
            StoredAccount(account, AccountSync(account, snapshot, consistency(account, snapshot, known), known, savedOperations = 0))
        }
    }

    private fun deactivateMissing(remote: List<BrokerAccount>) {
        val remoteIds = remote.map { it.brokerAccountId }.toSet()
        accounts.findAllActive()
            .filter { it.kind == AccountKind.REAL && it.brokerAccountId !in remoteIds }
            .forEach { accounts.upsert(it.copy(active = false)) }
    }

    private fun syncAccount(remote: BrokerAccount, now: Instant): AccountSync {
        val account = accounts.upsert(Account(null, remote.brokerAccountId, AccountKind.REAL, remote.name, active = true, brokerType = remote.type))
        val accountId = account.persistedId()
        val pending = broker.portfolio(account).copy(operationsSynced = false)
        snapshots.save(pending)

        val from = operations.latestTs(accountId)?.minus(OPERATIONS_OVERLAP) ?: remote.openedAt ?: HISTORY_START
        // BrokerPort excludes `to`; the reconciled snapshot includes operations exactly at takenAt.
        val window = broker.operations(account, from, maxOf(now, pending.takenAt.plusNanos(1)))
        operations.replaceSince(accountId, from, window)
        val snapshot = pending.copy(operationsSynced = true)
        snapshots.save(snapshot)

        val uids = snapshot.positions.map { it.instrumentUid } + window.mapNotNull { it.instrumentUid }
        val known = resolve(uids.toSet(), now)
        val held = snapshot.positions.mapNotNull { known[it.instrumentUid] }.associateBy { it.uid }
        return AccountSync(account, snapshot, consistency(account, snapshot, held), held, window.size)
    }

    /** Catalogue entries for [uids]: fresh stored ones as is, others fetched; a failed refresh keeps the stored entry. */
    private fun resolve(uids: Set<InstrumentUid>, now: Instant): Map<InstrumentUid, Instrument> {
        val stored = instruments.findByUids(uids).associateBy { it.uid }
        return uids.mapNotNull { uid ->
            val cached = stored[uid]
            if (cached != null && Duration.between(cached.updatedAt, now) < INSTRUMENT_TTL) {
                cached
            } else {
                fetch(uid)?.also(instruments::upsert) ?: cached
            }
        }.associateBy { it.uid }
    }

    private fun fetch(uid: InstrumentUid): Instrument? = try {
        broker.instrument(uid)
    } catch (e: BrokerException) {
        log.warn("Instrument {} not fetched: {}", uid, e.message)
        null
    }

    private fun Account.persistedId(): Long = requireNotNull(id) { "Account $brokerAccountId is not persisted" }

    companion object {
        private val log = LoggerFactory.getLogger(PortfolioSync::class.java)
        /** Re-read window: PROGRESS operations settle later and T-API operation ids may change. */
        val OPERATIONS_OVERLAP: Duration = Duration.ofDays(7)
        /** Bond nominals change on amortization; catalogue entries are refreshed weekly. */
        val INSTRUMENT_TTL: Duration = Duration.ofDays(7)
        /** History start when the broker does not report the account opening date. */
        val HISTORY_START: Instant = Instant.parse("2015-01-01T00:00:00Z")
    }

    private fun consistency(account: Account, snapshot: PortfolioSnapshot, known: Map<InstrumentUid, Instrument>): ConsistencyReport =
        if (account.brokerType == BrokerAccountType.DFA) ConsistencyReport(emptyList(), totalChecked = false)
        else PortfolioConsistency.check(snapshot, known)
}
