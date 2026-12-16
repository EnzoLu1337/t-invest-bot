package ru.enzolu.invest.digest.facts

import java.math.BigDecimal
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.portfolio.EventKind
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.PositionView
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric.*
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue.Day
import ru.enzolu.invest.domain.digest.FactValue.Decimal
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.time.moscowDate

internal fun AnalyticalFacts.bondFacts() {
    val exposures = mutableListOf<Fact>()
    val bonds = positions.filter { it.bond != null }
    for (view in bonds) {
        val ref = ref(view) ?: continue
        val schedule = view.bond?.schedule ?: continue
        val events = analysis.events.filter { it.instrumentUid == view.position.instrumentUid }
        for (event in events) {
            val kind = event.kind.name
            val date = raw(EVENT_DATE, Day(event.date), FactSource.MOEX_ISS, schedule.fetchedAt.moscowDate(),
                ref, kind, fetched = schedule.fetchedAt)
            val amount = event.amount ?: continue
            val perBond = when (event.kind) {
                EventKind.COUPON -> schedule.coupons.singleOrNull { it.date == event.date }?.value
                EventKind.MATURITY, EventKind.AMORTIZATION -> schedule.amortizations.singleOrNull {
                    it.date == event.date && it.maturity == (event.kind == EventKind.MATURITY)
                }?.value
                EventKind.OFFER -> null
            } ?: continue
            val payment = raw(INPUT_PAYMENT, Decimal(perBond, FactUnit.MONEY, schedule.faceUnit), FactSource.MOEX_ISS,
                event.date, ref, kind, fetched = schedule.fetchedAt)
            calc(EVENT_AMOUNT, amount.decimal(), "UpcomingEvents.payment * quantity", listOf(date, payment, quantity(ref)),
                ref, kind, event.date)
        }
        exposure(view, ref, schedule)?.let(exposures::add)
    }
    if (exposures.isNotEmpty() && exposures.size == bonds.size && analysis.rateSensitivity.missing.isEmpty()) {
        calc(RATE_UP_1PP, analysis.rateSensitivity.total.decimal(), "RateSensitivityCalculator.sum", exposures)
    }
}

private fun AnalyticalFacts.exposure(view: PositionView, ref: String, schedule: BondSchedule): Fact? {
    val impact = analysis.rateSensitivity.byInstrument[view.position.instrumentUid] ?: return null
    val clean = view.position.currentPrice ?: return null
    val accrued = view.position.accruedInterest ?: return null
    val duration = when (val metrics = view.bond?.metrics) {
        is FixedBondMetrics -> metrics.modifiedYears
        is FloaterMetrics -> metrics.durationYears
        null -> return null
    }
    val settle = MarketCalendar.rubBondSettlement(snapshot.tradingDate) ?: return null
    val cleanPrice = price(clean, ref, snapshot)
    val interest = raw(INPUT_ACCRUED, accrued.decimal(), FactSource.TINVEST, ref = ref, at = snapshot.takenAt)
    val inputs = mutableListOf(cleanPrice, quantity(ref), interest,
        calc(INPUT_SETTLEMENT, Day(settle), "MarketCalendar.rubBondSettlement", listOf(cleanPrice), ref))
    val source = FactSource.MOEX_ISS
    val fetched = schedule.fetchedAt
    for (coupon in schedule.coupons.filter { it.date > settle }) {
        val value = coupon.value?.let { Decimal(it, FactUnit.MONEY, schedule.faceUnit) } ?: Day(coupon.date)
        inputs += raw(INPUT_COUPON, value, source, coupon.date, ref, fetched = fetched)
    }
    for (payment in schedule.amortizations.filter { it.date > settle && it.value.signum() > 0 }) {
        inputs += raw(INPUT_REPAYMENT, Decimal(payment.value, FactUnit.MONEY, schedule.faceUnit), source,
            payment.date, ref, fetched = fetched)
    }
    for (offer in schedule.offers.filter { it.date > settle }) {
        inputs += raw(INPUT_OFFER, Decimal(offer.pricePercent ?: BigDecimal(100), FactUnit.PERCENT), source,
            offer.date, ref, fetched = fetched)
    }
    val method = if (view.bond.metrics is FloaterMetrics) "durationYears" else "modifiedYears"
    val years = calc(INPUT_DURATION, Decimal(duration, FactUnit.YEARS), "BondMath.metrics.$method", inputs, ref)
    val dirty = calc(INPUT_DIRTY, (view.position.marketValue + accrued).decimal(), "clean * quantity + accrued",
        listOf(cleanPrice, quantity(ref), interest), ref)
    return calc(INPUT_IMPACT, impact.decimal(), "-dirty * duration * 0.01", listOf(dirty, years), ref)
}
