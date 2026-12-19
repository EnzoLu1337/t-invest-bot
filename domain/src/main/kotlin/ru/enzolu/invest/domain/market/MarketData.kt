package ru.enzolu.invest.domain.market

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.portfolio.normalizeQuantity
import ru.enzolu.invest.domain.time.MOSCOW

enum class QuoteUnit { CURRENCY, PERCENT_OF_NOMINAL, POINTS }

/** Main-session extrema paired with the legal close from that exact session. */
data class SessionPrices(val low: BigDecimal, val high: BigDecimal, val close: BigDecimal) {
    init {
        requireCanonical(low, high, close)
        require(low.signum() > 0 && close in low..high)
    }
}

/** One trading day of a MOEX security or index from MOEX ISS history. */
data class DailyBar(
    val secid: String,
    val board: String,
    val date: LocalDate,
    val close: BigDecimal,
    val unit: QuoteUnit,
    val tradedValue: BigDecimal?,
    val accruedInterest: BigDecimal? = null,
    val yieldPercent: BigDecimal? = null,
    val durationDays: Int? = null,
    val main: SessionPrices? = null,
) {
    init {
        require(close.signum() > 0) { "Non-positive close of $secid on $date: $close" }
        require(main == null || (board == "TQBR" && unit == QuoteUnit.CURRENCY && main.close == close))
        requireCanonical(close, tradedValue, accruedInterest, yieldPercent)
    }
}

/** CBR key rate in effect on [date], percent per year. */
data class KeyRate(val date: LocalDate, val percent: BigDecimal) {
    init {
        require(percent.signum() > 0) { "Non-positive key rate on $date: $percent" }
        requireCanonical(percent)
    }
}

/** CBR official rate set for [date], RUB per one unit of [currency]. */
data class OfficialFx(val date: LocalDate, val currency: CurrencyCode, val rubPerUnit: BigDecimal) {
    init {
        require(currency != CurrencyCode.RUB) { "Official rate of RUB to itself" }
        require(rubPerUnit.signum() > 0) { "Non-positive rate of $currency on $date: $rubPerUnit" }
        requireCanonical(rubPerUnit)
    }

    fun toFxRate(): FxRate = FxRate(currency, CurrencyCode.RUB, rubPerUnit, date.atStartOfDay(MOSCOW).toInstant())
}

/** Point of the MOEX zero-coupon OFZ yield curve (G-curve). */
data class GCurvePoint(val date: LocalDate, val tenorYears: BigDecimal, val yieldPercent: BigDecimal) {
    init {
        require(tenorYears.signum() > 0) { "Non-positive tenor: $tenorYears" }
        requireCanonical(tenorYears, yieldPercent)
    }
}

/** Canonical decimal: no trailing zeros and never a negative scale. */
fun BigDecimal.canonical(): BigDecimal = normalizeQuantity()

internal fun requireCanonical(vararg values: BigDecimal?) {
    values.filterNotNull().forEach {
        require(it == it.canonical()) { "Decimal must be canonical, use canonical(): ${it.toPlainString()}" }
    }
}
