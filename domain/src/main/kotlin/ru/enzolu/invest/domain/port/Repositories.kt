package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

interface AccountRepository {
    /** Inserts or updates by brokerAccountId; returns the account with its database id. */
    fun upsert(account: Account): Account
    fun findByBrokerAccountId(brokerAccountId: String): Account?
    fun findAllActive(): List<Account>
}

interface InstrumentRepository {
    fun upsert(instrument: Instrument)
    fun findByUid(uid: InstrumentUid): Instrument?
    fun findByUids(uids: Collection<InstrumentUid>): List<Instrument>
}

/** Only snapshots strictly before these instants can predate the respective flags. */
data class SnapshotFlags(val presence: Instant = Instant.MIN, val operations: Instant = Instant.MIN)

interface PortfolioSnapshotRepository {
    fun snapshotFlags(): SnapshotFlags = SnapshotFlags()
    /** Inserts or replaces the snapshot for (accountId, tradingDate). */
    fun save(snapshot: PortfolioSnapshot)
    fun findLatest(accountId: Long): PortfolioSnapshot?
    fun findRange(accountId: Long, from: LocalDate, to: LocalDate): List<PortfolioSnapshot>
}

interface OperationRepository {
    /** Inserts new operations and updates state/amount of known ones (idempotent by accountId + brokerOpId). */
    fun saveAll(operations: List<Operation>)

    /** Operations at or after [from], ordered by time, then by insertion order. */
    fun findSince(accountId: Long, from: Instant): List<Operation>

    /** Time of the newest stored operation of the account; null when there is none. */
    fun latestTs(accountId: Long): Instant?

    /**
     * Replaces all stored operations of the account with `ts >= from` by [operations], in one transaction.
     * T-API operation ids may change over time, so a sync window is replaced rather than merged.
     */
    fun replaceSince(accountId: Long, from: Instant, operations: List<Operation>)
}
