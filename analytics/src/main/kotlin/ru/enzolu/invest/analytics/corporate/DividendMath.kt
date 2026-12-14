package ru.enzolu.invest.analytics.corporate

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset.UTC
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.portfolio.OperationLedger
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.supportsShareCalendar
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** One account and UID; [operations] includes unresolved movements in that account. */
data class Ownership(val uid: InstrumentUid, val latest: PortfolioSnapshot, val prior: List<PortfolioSnapshot>,
    val known: Map<InstrumentUid, Instrument>, val operations: List<Operation>)
enum class EstimateBasis { RETAIN, HISTORICAL, MISSING_SNAPSHOT, MOVEMENT, INCOMPLETE, TERMS }
data class Estimate(val basis: EstimateBasis, val amount: Money? = null, val pieces: BigDecimal? = null,
    val observedAt: Instant? = null)

object DividendMath {
    /** [row] must be a fresh, non-conflicting observation from the history for [Ownership.uid]. */
    fun estimate(row: DividendRow, ledger: Ownership, asOf: Instant): Estimate {
        val terms = row.cashTerms() ?: return Estimate(EstimateBasis.TERMS)
        if (ledger.known[ledger.uid]?.let { it.uid == ledger.uid && it.supportsShareCalendar() } != true) {
            return Estimate(EstimateBasis.TERMS)
        }
        val latest = ledger.latest
        val today = asOf.moscowDate()
        if (today <= terms.lastBuy) {
            if (latest.tradingDate != today) return Estimate(EstimateBasis.MISSING_SNAPSHOT)
            if (!latest.reliableAt(ledger, asOf)) return Estimate(EstimateBasis.INCOMPLETE)
            return estimateHolding(latest, ledger.uid, terms.amount, EstimateBasis.RETAIN)
        }

        val historical = ledger.prior.singleOrNull {
            it.accountId == latest.accountId && it.tradingDate == terms.lastBuy
        } ?: return Estimate(EstimateBasis.MISSING_SNAPSHOT)
        if (latest.tradingDate <= terms.lastBuy || !latest.operationsSynced || !historical.operationsSynced ||
            !latest.reliableAt(ledger, asOf) || !historical.reliableAt(ledger, asOf) ||
            historical.takenAt.atZone(MOSCOW).toLocalTime() < LocalTime.of(19, 0)
        ) return Estimate(EstimateBasis.INCOMPLETE)

        if (ledger.operations.any {
                it.accountId == latest.accountId && it.state == OperationState.EXECUTED &&
                    it.ts <= latest.takenAt && it.ts.moscowDate() == terms.lastBuy && it.canMove(ledger.uid)
            }) return Estimate(EstimateBasis.MOVEMENT)

        return estimateHolding(historical, ledger.uid, terms.amount, EstimateBasis.HISTORICAL)
    }

    private fun estimateHolding(snapshot: PortfolioSnapshot, uid: InstrumentUid, perShare: Money, basis: EstimateBasis): Estimate {
        val quantity = snapshot.positions.singleOrNull { it.instrumentUid == uid }?.quantity
            ?.takeIf { it.signum() > 0 && it.stripTrailingZeros().scale() <= 0 }
            ?: return Estimate(EstimateBasis.INCOMPLETE)
        return Estimate(basis, perShare * quantity, quantity, snapshot.takenAt)
    }

    internal fun comparison(start: BigDecimal, end: BigDecimal, dividend: BigDecimal) =
        Ratio((end + dividend - start).divide(start, BigMath.MC))

    /** Bars must be observations from the caller's main-session pair for this instrument. */
    fun adjusted(instrument: Instrument, history: EventHistory, start: DailyBar, end: DailyBar): Ratio? {
        if (!instrument.supportsShareCalendar() || end.date != start.date.plusDays(1)) return null
        if (listOf(start, end).any {
                it.secid != instrument.ticker || it.board != instrument.classCode ||
                    it.unit != QuoteUnit.CURRENCY || it.close.signum() <= 0
            }) return null

        val latest = history.latest?.takeIf { it.key == CorporateKey(instrument.uid, CorporateKind.DIVIDEND) }
            ?: return null
        val row = history.active.filterIsInstance<DividendRow>().singleOrNull { it.lastBuy?.calendarDay() == start.date }
            ?: return null
        val amount = row.cashTerms()?.amount ?: return null
        if (row.day < end.date || (row.payment != null && row.paymentDay() == null)) return null
        if (row.close?.let { it.currency != CurrencyCode.RUB || it.amount.compareTo(start.close) != 0 } == true) return null

        val observed = latest.rows.orEmpty().filterIsInstance<DividendRow>()
        if (observed.any {
                it.day != row.day && it.type != "Cancelled" && it.lastBuy?.includesDay(start.date) == true
            }) return null
        val alternatives = observed.groupBy(DividendRow::day)
        if (history.ambiguous.any { day ->
                val variants = alternatives[day].orEmpty()
                variants.any { it.lastBuy?.includesDay(start.date) == true } ||
                    (day >= end.date && (variants.isEmpty() || variants.any { it.lastBuy == null }))
            }) return null
        if (observed.any {
                it.type.contains("split", ignoreCase = true) &&
                    (it.at.includesDay(start.date) || it.at.includesDay(end.date) || it.lastBuy?.includesDay(start.date) == true)
            }) return null

        return comparison(start.close, end.close, amount.amount)
    }
}

private fun PortfolioSnapshot.reliableAt(ledger: Ownership, asOf: Instant): Boolean =
    takenAt <= asOf && takenAt.moscowDate() == tradingDate && totalValueObserved && cashObserved &&
        PortfolioConsistency.check(this, ledger.known).ok

private fun Operation.canMove(uid: InstrumentUid): Boolean =
    (instrumentUid == null || instrumentUid == uid) && when (type) {
        OperationType.BUY, OperationType.SELL, OperationType.AMORTIZATION, OperationType.REPAYMENT -> true
        OperationType.OTHER -> !OperationLedger.isExternal(this) && rawType != DIVIDEND_TRANSFER
        else -> false
    }

internal data class CashTerms(val lastBuy: LocalDate, val amount: Money)

internal fun DividendRow.cashTerms(): CashTerms? {
    if ((!type.isBlank() && type != "Regular Cash") || at.calendarDay() == null) return null
    val last = lastBuy?.calendarDay()?.takeIf { it <= day } ?: return null
    val perShare = amount?.takeIf { it.currency == CurrencyCode.RUB && it.amount.signum() > 0 } ?: return null
    return CashTerms(last, perShare)
}

internal fun DividendRow.paymentDay(): LocalDate? = payment?.calendarDay()?.takeIf { it >= day }

private fun Instant.calendarDay(): LocalDate? = atOffset(UTC).toLocalDate().takeIf { it == moscowDate() }

private fun Instant.includesDay(day: LocalDate): Boolean = atOffset(UTC).toLocalDate() == day || moscowDate() == day
