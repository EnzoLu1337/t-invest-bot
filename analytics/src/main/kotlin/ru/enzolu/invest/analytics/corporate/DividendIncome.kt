package ru.enzolu.invest.analytics.corporate

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.OperationLedger
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

internal const val DIVIDEND_TRANSFER = "OPERATION_TYPE_DIVIDEND_TRANSFER"

enum class Match { LIKELY, UNRESOLVED, NO_LINK }

data class CreditEvidence(val day: LocalDate, val amount: Money)
data class DividendLink(val match: Match, val credit: CreditEvidence? = null)

object DividendIncome {
    /**
     * Use one UID, all its current competing [rows], and estimates only for active, unambiguous terms.
     * The caller selects the latest non-future snapshot and handles its freshness as of the read.
     * [unconfirmedCancellations] can compete but never authorize a link. [canLink] checks date coverage for an
     * otherwise unique eligible credit. [Match.NO_LINK] does not guarantee that no payment was made.
     */
    fun reconcile(
        rows: List<DividendRow>,
        estimates: Map<DividendRow, Estimate>,
        ledger: Ownership,
        unconfirmedCancellations: Set<DividendRow> = emptySet(),
        canLink: (creditDay: LocalDate) -> Boolean = { true },
    ): Map<DividendRow, Match> = links(rows, estimates, ledger, unconfirmedCancellations, canLink).mapValues { it.value.match }

    fun links(
        rows: List<DividendRow>,
        estimates: Map<DividendRow, Estimate>,
        ledger: Ownership,
        unconfirmedCancellations: Set<DividendRow> = emptySet(),
        canLink: (creditDay: LocalDate) -> Boolean = { true },
    ): Map<DividendRow, DividendLink> {
        val snapshot = ledger.latest
        val windows = rows.filter { it.type != "Cancelled" || it in unconfirmedCancellations }.associateWith { it.creditWindow() }
        val currencies = windows.keys.associateWith { it.amount?.currency ?: estimates[it]?.amount?.currency }
        val synced = snapshot.operationsSynced && snapshot.takenAt.moscowDate() == snapshot.tradingDate
        val byRow = mutableMapOf<DividendRow, MutableList<CandidateCredit>>()
        val currencyMismatches = mutableSetOf<DividendRow>()
        if (synced) {
            for (credit in ledger.operations) {
                if (credit.accountId != snapshot.accountId || credit.ts > snapshot.takenAt || !credit.isBookedIncome() ||
                    credit.type != OperationType.DIVIDEND || credit.amount.amount.signum() <= 0 ||
                    (credit.instrumentUid != null && credit.instrumentUid != ledger.uid)
                ) continue

                val day = credit.ts.moscowDate()
                val candidates = mutableListOf<DividendRow>()
                for ((row, window) in windows) {
                    if (day !in window) continue
                    val currency = currencies[row]
                    if (currency == null || currency == credit.amount.currency) candidates += row
                    else currencyMismatches += row
                }
                val candidate = CandidateCredit(credit, candidates.size == 1)
                for (row in candidates) byRow.getOrPut(row) { mutableListOf() }.add(candidate)
            }
        }
        return rows.associateWith { row ->
            val window = windows[row]
            val candidates = byRow[row].orEmpty()
            val candidate = candidates.singleOrNull()
            val estimate = estimates[row]
            when {
                window == null -> DividendLink(Match.NO_LINK)
                row in unconfirmedCancellations || !synced || window.last == null -> DividendLink(Match.UNRESOLVED)
                candidates.isEmpty() -> DividendLink(if (row in currencyMismatches) Match.UNRESOLVED else Match.NO_LINK)
                candidate?.unique == true && candidate.credit.instrumentUid == ledger.uid &&
                    candidate.credit.amount == estimate?.amount && canLink(candidate.credit.ts.moscowDate()) -> {
                    val status = if (estimate.basis == EstimateBasis.LEDGER_ONLY) Match.UNRESOLVED else Match.LIKELY
                    DividendLink(status, CreditEvidence(candidate.credit.ts.moscowDate(), candidate.credit.amount))
                }
                else -> DividendLink(Match.UNRESOLVED)
            }
        }
    }

    /** A pre-window booking can block a forecast, never establish a link or prove ownership. */
    fun hasEarlyCredit(row: DividendRow, ledger: Ownership): Boolean {
        val window = row.creditWindow()
        if (window.last == null || window.first <= row.day || row.day > ledger.latest.tradingDate) return false
        return ledger.operations.any { op ->
            op.accountId == ledger.latest.accountId && op.instrumentUid == ledger.uid && op.ts <= ledger.latest.takenAt &&
                op.type == OperationType.DIVIDEND && op.isBookedIncome() && op.amount.amount.signum() > 0 &&
                op.amount.currency == row.amount?.currency && op.ts.moscowDate() in row.day..<window.first
        }
    }

    /** YTD ledger for one account; retain signs and unresolved instruments even when coverage is partial. */
    fun booked(snapshot: PortfolioSnapshot, operations: List<Operation>, asOf: Instant): List<Operation> =
        bookedSince(snapshot, operations, asOf, asOf.moscowDate().withDayOfYear(1))

    fun bookedSince(snapshot: PortfolioSnapshot, operations: List<Operation>, asOf: Instant, from: LocalDate): List<Operation> {
        val start = from.atStartOfDay(MOSCOW).toInstant()
        val cutoff = minOf(snapshot.takenAt, asOf)
        return operations.filter { it.accountId == snapshot.accountId && it.ts in start..cutoff && it.isBookedIncome() }
    }

    /** Currency subtotals for the result of [booked] for one account. */
    fun totals(booked: List<Operation>): Map<CurrencyCode, CashFlowSummary> =
        booked.groupBy { it.amount.currency }.mapValues { (currency, operations) ->
            OperationLedger.summarize(operations, currency)
        }
}

private fun Operation.isBookedIncome(): Boolean = state == OperationState.EXECUTED && rawType != DIVIDEND_TRANSFER &&
    (type == OperationType.DIVIDEND || type == OperationType.COUPON)

private data class CandidateCredit(val credit: Operation, val unique: Boolean)

private data class CreditWindow(val first: LocalDate, val last: LocalDate?) {
    operator fun contains(date: LocalDate): Boolean = date >= first && (last == null || date <= last)
}

private fun DividendRow.creditWindow(): CreditWindow {
    val recordDay = day
    val paymentDay = paymentDay()
    // An uncertain date can block another link, but cannot authorize one or supply a payout date.
    if (recordDay != at.moscowDate() || paymentDay == null) return CreditWindow(minOf(recordDay, at.moscowDate()), null)
    val first = maxOf(recordDay, paymentDay.minusDays(7))
    val last = paymentDay.plusDays(30)
    return CreditWindow(first, last)
}
