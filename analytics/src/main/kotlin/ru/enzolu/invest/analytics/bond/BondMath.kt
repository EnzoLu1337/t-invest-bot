package ru.enzolu.invest.analytics.bond

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.math.DayCount
import ru.enzolu.invest.analytics.math.Discounting
import ru.enzolu.invest.analytics.math.RootFinder
import ru.enzolu.invest.analytics.math.TimedAmount
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.money.Ratio

enum class YieldBasis { MATURITY, OFFER }

sealed interface BondMetrics

/**
 * Coupons known up to [horizon] (maturity or the nearest offer; coupons after an offer may be unset):
 * yield to [horizon], effective annual, ACT/365.
 */
data class FixedBondMetrics(
    val basis: YieldBasis,
    val horizon: LocalDate,
    val ytm: Ratio,
    val macaulayYears: BigDecimal,
    val modifiedYears: BigDecimal,
) : BondMetrics

/**
 * Floating flag or a coupon not yet set up to the horizon: no YTM (spec §7.3); duration ≈ years to the next coupon
 * (the next reset).
 */
data class FloaterMetrics(val nextCoupon: LocalDate, val durationYears: BigDecimal) : BondMetrics

object BondMath {
    private val LOW = BigDecimal("-0.99")
    private val HIGH = BigDecimal("10")
    private val TOLERANCE = BigDecimal("1e-12")
    private val PAR_PERCENT = BigDecimal(100)
    private const val YEARS_SCALE = 6

    /**
     * Metrics on [settle] for one bond priced at [dirtyPrice] (clean price + accrued interest, face currency).
     * The horizon is the nearest offer before the last repayment, otherwise the last repayment. Only coupons up to
     * the horizon must be known: MOEX publishes the coupons after a put offer with a null value until the issuer
     * sets the rate. The [floating] flag or an unknown coupon up to the horizon gives [FloaterMetrics].
     * Null without future principal (perpetual or repaid bonds) or without a yield in −99 %..1000 %.
     */
    fun metrics(schedule: BondSchedule, floating: Boolean, settle: LocalDate, dirtyPrice: BigDecimal): BondMetrics? {
        require(dirtyPrice.signum() > 0) { "Non-positive dirty price of ${schedule.secid}: $dirtyPrice" }
        val principal = schedule.amortizations.filter { it.date > settle && it.value.signum() > 0 }.sortedBy { it.date }
        if (principal.isEmpty()) return null
        val lastRepayment = principal.last().date
        val coupons = schedule.coupons.filter { it.date > settle && it.date <= lastRepayment }.sortedBy { it.date }
        val offer = schedule.offers.filter { it.date > settle && it.date < lastRepayment }.minByOrNull { it.date }
        val horizon = offer?.date ?: lastRepayment
        if (floating || coupons.any { it.date <= horizon && it.value == null }) {
            val next = coupons.firstOrNull()?.date ?: lastRepayment
            return FloaterMetrics(next, DayCount.years(settle, next).setScale(YEARS_SCALE, RoundingMode.HALF_EVEN))
        }
        val timed = cashFlows(coupons, principal, offer, horizon).map { (date, amount) ->
            TimedAmount(DayCount.years(settle, date), amount)
        }
        val ytm = RootFinder.bisect(LOW, HIGH, TOLERANCE) { rate -> Discounting.presentValue(timed, rate) - dirtyPrice }
            ?: return null
        val macaulay = Discounting.timeWeightedPresentValue(timed, ytm).divide(dirtyPrice, BigMath.MC)
        val modified = macaulay.divide(BigDecimal.ONE + ytm, BigMath.MC)
        return FixedBondMetrics(
            basis = if (offer == null) YieldBasis.MATURITY else YieldBasis.OFFER,
            horizon = horizon,
            ytm = Ratio(ytm),
            macaulayYears = macaulay.setScale(YEARS_SCALE, RoundingMode.HALF_EVEN),
            modifiedYears = modified.setScale(YEARS_SCALE, RoundingMode.HALF_EVEN),
        )
    }

    /**
     * Coupons and repayments up to [horizon]; at an offer the outstanding principal is redeemed at the offer price.
     * Coupons up to [horizon] are known: [metrics] returns [FloaterMetrics] otherwise.
     */
    private fun cashFlows(
        coupons: List<Coupon>,
        principal: List<Amortization>,
        offer: Offer?,
        horizon: LocalDate,
    ): List<Pair<LocalDate, BigDecimal>> = buildList {
        coupons.filter { it.date <= horizon }.forEach { add(it.date to it.value!!) }
        principal.filter { it.date <= horizon }.forEach { add(it.date to it.value) }
        if (offer != null) {
            val outstanding = principal.filter { it.date > horizon }.fold(BigDecimal.ZERO) { acc, it -> acc + it.value }
            add(horizon to outstanding.multiply(offer.pricePercent ?: PAR_PERCENT).movePointLeft(2))
        }
    }
}
