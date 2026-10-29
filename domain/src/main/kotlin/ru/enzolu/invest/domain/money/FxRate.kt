package ru.enzolu.invest.domain.money

import java.math.BigDecimal
import java.time.Instant

/** Units of [to] per one unit of [from], valid at [asOf]. */
data class FxRate(val from: CurrencyCode, val to: CurrencyCode, val rate: BigDecimal, val asOf: Instant) {
    init {
        require(from != to) { "FX rate must convert between different currencies" }
        require(rate.signum() > 0) { "FX rate must be positive: $rate" }
    }

    fun convert(money: Money): Money {
        require(money.currency == from) { "Expected $from, got ${money.currency}" }
        return Money(money.amount * rate, to)
    }
}
