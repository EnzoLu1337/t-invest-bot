package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.math.MathContext
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.money.Money

/** Interest the cash would earn at the key rate (spec §7.4); a proxy, and labelled so in output. */
data class CashOpportunityCost(val cash: Money, val keyRate: KeyRate, val perYear: Money, val perMonth: Money) {
    companion object {
        private val MONTHS = BigDecimal(12)

        /** Null when there is no positive cash. */
        fun of(cash: Money, keyRate: KeyRate): CashOpportunityCost? {
            if (cash.amount.signum() <= 0) return null
            val perYear = cash * keyRate.percent.movePointLeft(2)
            val perMonth = Money(perYear.amount.divide(MONTHS, MathContext.DECIMAL128), cash.currency)
            return CashOpportunityCost(cash, keyRate, perYear, perMonth)
        }
    }
}
