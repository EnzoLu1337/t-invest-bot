package ru.enzolu.invest.domain.portfolio

import java.math.BigDecimal

/**
 * Canonical form of an instrument quantity: no trailing zeros and never a negative scale (10, not 1E+1 or
 * 10.000000000). T-API quotations have scale 9 and PostgreSQL returns numeric(24,9); one canonical form keeps
 * equality of domain objects independent of the source.
 */
fun BigDecimal.normalizeQuantity(): BigDecimal {
    val stripped = stripTrailingZeros()
    return if (stripped.scale() < 0) stripped.setScale(0) else stripped
}

internal fun requireNormalizedQuantity(quantity: BigDecimal) {
    require(quantity == quantity.normalizeQuantity()) {
        "Quantity must be normalized with normalizeQuantity(): ${quantity.toPlainString()}"
    }
}
