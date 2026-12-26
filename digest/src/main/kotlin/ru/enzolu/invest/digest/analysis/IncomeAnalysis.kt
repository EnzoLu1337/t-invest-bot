package ru.enzolu.invest.digest.analysis

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import ru.enzolu.invest.analytics.portfolio.FinancialHistory
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository

data class IncomeView(val from: LocalDate, val through: LocalDate, val accounts: List<IncomeAccount>, val allHistory: Boolean = false)

data class IncomeAccount(
    val name: String,
    val takenAt: Instant?,
    val history: FinancialHistory?,
    val instruments: Map<InstrumentUid, Instrument>,
    val recovered: Set<Instant> = emptySet(),
    val accountRef: String? = null,
    val label: String = name,
)

class IncomeAnalysis(
    private val snapshots: PortfolioSnapshotRepository,
    private val operations: OperationRepository,
    private val instruments: InstrumentRepository,
    private val bars: MarketBarRepository,
    private val actions: InstrumentActionsSource,
) {
    fun read(stored: List<StoredAccount>, asOf: Instant, from: LocalDate?, through: LocalDate): IncomeView {
        require(through <= asOf.moscowDate() && (from == null || from <= through))
        val changes = actions.load()
        val since = (from ?: LocalDate.EPOCH).minusDays(8)
        val sessions by lazy { bars.findRange("IMOEX", "SNDX", since, through).map { it.date }.toSet() }
        val eligible = stored.filter { it.account.active && it.account.kind == AccountKind.REAL &&
            it.account.brokerType != BrokerAccountType.DFA }.sortedBy { it.account.id }
        val names = eligible.groupingBy { it.account.name }.eachCount()
        val accounts = eligible.mapIndexed { index, entry ->
            val name = entry.account.name
            val label = if (names[name] == 1) name else "$name · ${index + 1}"
            val accountRef = entry.account.id?.let(::incomeAccountRef)
            val snapshot = entry.sync?.snapshot?.takeIf { it.takenAt <= asOf && it.accountId == entry.account.id }
                ?: return@mapIndexed IncomeAccount(name, null, null, emptyMap(), accountRef = accountRef, label = label)
            val ops = operations.findSince(snapshot.accountId, Instant.EPOCH)
                .filter { it.accountId == snapshot.accountId && it.ts <= asOf }
            val prior = snapshots.findRange(snapshot.accountId, LocalDate.EPOCH, snapshot.tradingDate.minusDays(1))
            val ids = ops.mapNotNull { it.instrumentUid }.toSet() + changes?.uids.orEmpty() +
                (prior + snapshot).flatMap { it.positions }.map { it.instrumentUid }
            val known = instruments.findByUids(ids).associateBy { it.uid }
            val prices = known.mapValues { (_, instrument) ->
                val series = MarketDataSync.seriesOf(instrument)
                if (series == null) emptyList() else bars.findRange(series.secid, series.board, since, through)
            }
            val recovered = recover(snapshot, prior, ops)
            IncomeAccount(name, snapshot.takenAt, FinancialHistory(snapshot, prior, ops, known, changes, prices, sessions, recovered),
                known, recovered.map { it.takenAt }.toSet(), accountRef, label)
        }
        val earliest = accounts.mapNotNull { it.history?.firstDay }.minOrNull() ?: through
        return IncomeView(from ?: minOf(earliest, through), through, accounts, allHistory = from == null)
    }

    /** Local selector only. Never include a broker identifier, mutable name or list ordinal. */
    private fun incomeAccountRef(id: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("income-account-v1:$id".toByteArray())
        return "inc-" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest.copyOf(16))
    }

    /** Allow only a contiguous, corroborated path back from a checked snapshot. No legacy FIFO anchors. */
    private fun recover(latest: PortfolioSnapshot, prior: List<PortfolioSnapshot>, ops: List<Operation>): List<PortfolioSnapshot> {
        if (!latest.operationsSynced || !latest.cashObserved || !latest.totalValueObserved || prior.all { it.operationsSynced })
            return emptyList()
        val flags = snapshots.snapshotFlags()
        val recovered = mutableListOf<PortfolioSnapshot>()
        var end = latest
        for (start in prior.sortedByDescending { it.takenAt }) {
            if (start.accountId != latest.accountId || start.tradingDate >= end.tradingDate || start.takenAt.moscowDate() != start.tradingDate) break
            if (!start.operationsSynced || !start.totalValueObserved || !start.cashObserved) {
                if (!start.operationsSynced && start.takenAt >= flags.operations) break
                val interval = ops.filter { it.state == OperationState.EXECUTED && it.ts > start.takenAt && it.ts <= end.takenAt }
                if (!flags.reconciles(start, end, interval)) break
                recovered += start
            }
            end = start
        }
        return recovered
    }
}
