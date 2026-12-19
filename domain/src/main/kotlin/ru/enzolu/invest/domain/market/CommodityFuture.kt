package ru.enzolu.invest.domain.market

import java.math.BigDecimal
import java.time.LocalDate

/** Supported front-month FORTS commodity contracts shown in the market overview. */
enum class CommodityFutureKind(val assetCode: String) {
    BRENT("BR"),
    GOLD("GOLD"),
    NATURAL_GAS("NG"),
}

data class CommodityFuture(
    val kind: CommodityFutureKind,
    val secid: String,
    val contractDate: LocalDate,
    val date: LocalDate,
    val close: BigDecimal,
    val previousClose: BigDecimal?,
) {
    init {
        require(secid.matches(Regex("[A-Z0-9._-]{1,32}")))
        require(contractDate >= date)
        require(close.signum() > 0)
        require(previousClose == null || previousClose.signum() > 0)
    }
}
