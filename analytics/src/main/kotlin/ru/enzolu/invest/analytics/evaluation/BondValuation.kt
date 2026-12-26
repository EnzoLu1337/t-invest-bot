package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import ru.enzolu.invest.domain.digest.BondQuoteBasis
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit

/** MOEX quotes are clean points. Accrued interest is already RUB per piece. */
fun dirtyRubPerPiece(points: BigDecimal, nominalRub: BigDecimal, accruedRub: BigDecimal): BigDecimal {
    require(points.signum() > 0 && nominalRub.signum() > 0 && accruedRub.signum() >= 0)
    return points.multiply(nominalRub).movePointLeft(2) + accruedRub
}

fun BondQuoteBasis.valueAt(bar: DailyBar): BigDecimal? {
    if (bar.secid != code || bar.board != board || bar.unit != QuoteUnit.PERCENT_OF_NOMINAL) return null
    if (bar.date !in date..(nominalValidThrough ?: date)) return null
    val accrued = bar.accruedInterest?.takeIf { it.signum() >= 0 } ?: return null
    return dirtyRubPerPiece(bar.close, nominalRub, accrued)
}
