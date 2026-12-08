package ru.enzolu.invest.domain.market

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.money.CurrencyCode

data class Coupon(val date: LocalDate, val recordDate: LocalDate?, val startDate: LocalDate?, val value: BigDecimal?, val ratePercent: BigDecimal?) {
    init { requireCanonical(value, ratePercent) }
}

data class Amortization(val date: LocalDate, val value: BigDecimal, val maturity: Boolean) {
    init {
        require(value.signum() >= 0) { "Negative amortization on $date: $value" }
        requireCanonical(value)
    }
}

data class Offer(val date: LocalDate, val type: String?, val pricePercent: BigDecimal?) {
    init { requireCanonical(pricePercent) }
}

data class BondSchedule(
    val secid: String,
    val faceUnit: CurrencyCode,
    val coupons: List<Coupon>,
    val amortizations: List<Amortization>,
    val offers: List<Offer>,
    val fetchedAt: Instant,
)

data class SecurityInfo(
    val secid: String,
    val emitterId: String?,
    val bondType: String?,
    val bondSubtype: String?,
    val hasDefault: Boolean,
    val hasTechnicalDefault: Boolean,
    val fetchedAt: Instant,
    val securityType: String? = null,
    val secSubtype: String? = null,
    val qualifiedOnly: Boolean? = null,
)
