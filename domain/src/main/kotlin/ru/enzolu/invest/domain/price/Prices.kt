package ru.enzolu.invest.domain.price

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.money.Money

enum class PriceBasis { MAIN_SESSION_CLOSE, LAST_TRADE, BID, ASK, PORTFOLIO_SNAPSHOT }

/** Price of one unit of a share, fund or currency. */
data class Price(val value: Money, val basis: PriceBasis, val asOf: Instant) {
    init {
        require(!value.isNegative()) { "Negative price: $value" }
    }
}

/** Bond price in percent of the current nominal (as quoted on MOEX and in T-API market data). */
data class BondPrice(val percentOfNominal: BigDecimal, val basis: PriceBasis, val asOf: Instant) {
    init {
        require(percentOfNominal.signum() >= 0) { "Negative bond price: $percentOfNominal" }
    }

    fun cleanValue(nominal: Money): Money = nominal * percentOfNominal.movePointLeft(2)

    fun dirtyValue(nominal: Money, accruedInterest: Money): Money = cleanValue(nominal) + accruedInterest
}
