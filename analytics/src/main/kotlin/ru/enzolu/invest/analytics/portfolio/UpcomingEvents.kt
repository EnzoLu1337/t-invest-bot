package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Position

enum class EventKind { COUPON, AMORTIZATION, MATURITY, OFFER }

/** A bond event of a held position; [amount] is for the whole position, null when unknown. */
data class BondEvent(val date: LocalDate, val kind: EventKind, val instrumentUid: InstrumentUid, val amount: Money?)

/** Spec §7.4: coupons, amortizations, maturities and offers of held bonds in the coming days. */
object UpcomingEvents {

    fun of(positions: List<Position>, schedules: Map<InstrumentUid, BondSchedule>, today: LocalDate, days: Long = 14): List<BondEvent> {
        val until = today.plusDays(days)
        fun inWindow(date: LocalDate) = date > today && date <= until
        return positions.flatMap { position ->
            val schedule = schedules[position.instrumentUid] ?: return@flatMap emptyList()
            val uid = position.instrumentUid
            fun total(perBond: BigDecimal?) = perBond?.let { Money(it * position.quantity, schedule.faceUnit) }
            val coupons = schedule.coupons.filter { inWindow(it.date) }
                .map { BondEvent(it.date, EventKind.COUPON, uid, total(it.value)) }
            val repayments = schedule.amortizations.filter { inWindow(it.date) && it.value.signum() > 0 }
                .map { BondEvent(it.date, if (it.maturity) EventKind.MATURITY else EventKind.AMORTIZATION, uid, total(it.value)) }
            val offers = schedule.offers.filter { inWindow(it.date) }.map { BondEvent(it.date, EventKind.OFFER, uid, null) }
            coupons + repayments + offers
        }.sortedWith(compareBy({ it.date }, { it.kind }))
    }
}
