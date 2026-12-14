package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.LimitLevels

internal fun fraction(value: BigDecimal, total: BigDecimal) =
    Ratio(value.divide(total, Ratio.SCALE, RoundingMode.HALF_EVEN))

/** Subject is the internal grouping key, not a user-facing name. */
class LimitReading internal constructor(
    val subject: String, val actual: Ratio, val threshold: Ratio,
    val limit: LimitRef? = null, val levels: LimitLevels? = null, val rule: HardRule? = null,
) {
    val key get() = limit?.key
    val minimum get() = rule == HardRule.MIN_CASH_AFTER_PLAN
    val margin get() = if (minimum) actual - threshold else threshold - actual
    val breached get() = margin.value.signum() < 0
    fun sameConstraint(other: LimitReading) = limit == other.limit && rule == other.rule && subject == other.subject
}

/** All scenarios share a single portfolio, profile, price and policy. Next means maximum + one whole lot. */
data class TradeInspection(
    val result: ProFormaResult, val maximum: ProFormaResult,
    val requested: List<LimitReading> = emptyList(), val allowed: List<LimitReading> = emptyList(),
    val atMaximum: List<LimitReading> = emptyList(), val next: List<LimitReading> = emptyList(),
    val requestedCost: BigDecimal? = null, val cashBinds: Boolean = false,
    val before: List<LimitReading> = emptyList(),
)
