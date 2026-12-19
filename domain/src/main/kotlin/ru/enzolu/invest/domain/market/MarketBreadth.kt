package ru.enzolu.invest.domain.market

import java.math.BigDecimal
import java.time.LocalDate

/** Count of TQBR securities with a valid close pair for one trading date. */
data class MarketBreadth(
    val date: LocalDate,
    val advancers: Int,
    val decliners: Int,
    val unchanged: Int,
    val tradedValue: BigDecimal?,
) {
    init {
        require(advancers >= 0 && decliners >= 0 && unchanged >= 0)
        require(advancers + decliners + unchanged > 0)
        require(tradedValue == null || tradedValue.signum() >= 0)
    }
}
