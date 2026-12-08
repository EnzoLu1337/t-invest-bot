package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.policy.AssetClass

data class Holding(val uid: InstrumentUid, val type: InstrumentType, val pieces: BigDecimal, val valueRub: BigDecimal,
                   val profile: InstrumentProfile)
data class PortfolioState(val holdings: List<Holding>, val cashRub: BigDecimal) {
    val totalRub: BigDecimal get() = holdings.fold(cashRub) { total, holding -> total + holding.valueRub }
}

fun assetClassOf(type: InstrumentType): AssetClass = when (type) {
    InstrumentType.SHARE -> AssetClass.SHARES
    InstrumentType.BOND -> AssetClass.BONDS
    InstrumentType.ETF -> AssetClass.FUNDS
    InstrumentType.CURRENCY -> AssetClass.CASH
}
