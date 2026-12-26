package ru.enzolu.invest.digest.decision

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.domain.digest.BondQuoteBasis
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.time.moscowDate

/** Cross-check an exact MOEX close with the instrument and dirty price used for local policy checks. */
internal fun Instrument.bondQuote(
    bar: DailyBar?,
    schedule: BondSchedule?,
    capturedAt: Instant,
    referenceRub: BigDecimal,
): BondQuoteBasis? {
    if (type != InstrumentType.BOND || currency != CurrencyCode.RUB || bar == null ||
        bar.secid != ticker || bar.board != classCode || bar.unit != QuoteUnit.PERCENT_OF_NOMINAL ||
        bar.date != MarketCalendar.expectedCloseDate(capturedAt) || updatedAt > capturedAt) return null
    val current = nominal?.takeIf { it.currency == CurrencyCode.RUB && it.amount.signum() > 0 } ?: return null
    val accrued = bar.accruedInterest ?: return null
    val principal = schedule?.takeIf {
        it.secid == ticker && it.faceUnit == CurrencyCode.RUB && it.fetchedAt <= capturedAt &&
            it.fetchedAt > capturedAt.minus(MarketDataSync.REFERENCE_MAX_AGE)
    }?.amortizations
    val future = principal.orEmpty().filter { it.date > bar.date }.sortedBy { it.date }
    val complete = future.lastOrNull()?.maturity == true && future.count { it.maturity } == 1 &&
        future.all { it.value.signum() > 0 } && future.sumOf { it.value }.compareTo(current.amount) == 0
    val through = if (complete) future.first().date.minusDays(1) else null
    val asOf = updatedAt.moscowDate()
    // Never use a later catalogue value to price an earlier bar. A cached nominal needs a verified schedule.
    if (asOf > bar.date || asOf < bar.date && (!complete ||
            principal.orEmpty().any { it.date > asOf && it.date <= bar.date })) return null
    return BondQuoteBasis(uid, ticker, classCode, bar.date, bar.close, current.amount, accrued,
        bondTickPoints, through).takeIf { it.matches(uid, ticker, bar.date, referenceRub) }
}
