package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

interface AccountRepository {
    /** Inserts or updates by brokerAccountId; returns the account with its database id. Keeps the stored cursor. */
    fun upsert(account: Account): Account
    fun findByBrokerAccountId(brokerAccountId: String): Account?
    fun findAllActive(): List<Account>
    fun updateOperationsCursor(accountId: Long, cursor: String?)
}

interface InstrumentRepository {
    fun upsert(instrument: Instrument)
    fun findByUid(uid: InstrumentUid): Instrument?
    fun findByUids(uids: Collection<InstrumentUid>): List<Instrument>
}

interface PortfolioSnapshotRepository {
    /** Inserts or replaces the snapshot for (accountId, tradingDate). */
    fun save(snapshot: PortfolioSnapshot)
    fun findLatest(accountId: Long): PortfolioSnapshot?
    fun findRange(accountId: Long, from: LocalDate, to: LocalDate): List<PortfolioSnapshot>
}

interface OperationRepository {
    /** Inserts new operations and updates state/amount of known ones (idempotent by brokerOpId). */
    fun saveAll(operations: List<Operation>)
    fun findSince(accountId: Long, from: Instant): List<Operation>
}
