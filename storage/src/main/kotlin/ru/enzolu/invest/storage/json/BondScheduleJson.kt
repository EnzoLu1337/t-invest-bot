package ru.enzolu.invest.storage.json

import java.math.BigDecimal
import java.time.LocalDate
import kotlinx.serialization.Serializable
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.canonical

/** jsonb body of `bond_schedule.schedule`; secid, face unit and fetch time are columns. Dates are ISO strings. */
@Serializable
internal data class BondScheduleJson(
    val coupons: List<CouponJson>,
    val amortizations: List<AmortizationJson>,
    val offers: List<OfferJson>,
)

@Serializable
internal data class CouponJson(
    val date: String,
    val recordDate: String? = null,
    val startDate: String? = null,
    val value: String? = null,
    val ratePercent: String? = null,
)

@Serializable
internal data class AmortizationJson(val date: String, val value: String, val maturity: Boolean)

@Serializable
internal data class OfferJson(val date: String, val type: String? = null, val pricePercent: String? = null)

internal fun Coupon.toJson() = CouponJson(
    date.toString(), recordDate?.toString(), startDate?.toString(), value?.toPlainString(), ratePercent?.toPlainString(),
)

internal fun CouponJson.toDomain() = Coupon(
    LocalDate.parse(date),
    recordDate?.let(LocalDate::parse),
    startDate?.let(LocalDate::parse),
    value?.let { BigDecimal(it).canonical() },
    ratePercent?.let { BigDecimal(it).canonical() },
)

internal fun Amortization.toJson() = AmortizationJson(date.toString(), value.toPlainString(), maturity)

internal fun AmortizationJson.toDomain() = Amortization(LocalDate.parse(date), BigDecimal(value).canonical(), maturity)

internal fun Offer.toJson() = OfferJson(date.toString(), type, pricePercent?.toPlainString())

internal fun OfferJson.toDomain() = Offer(LocalDate.parse(date), type, pricePercent?.let { BigDecimal(it).canonical() })
