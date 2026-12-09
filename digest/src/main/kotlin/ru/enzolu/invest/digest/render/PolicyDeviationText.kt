package ru.enzolu.invest.digest.render

import ru.enzolu.invest.analytics.policy.AllocationBreach
import ru.enzolu.invest.analytics.policy.BreachLevel
import ru.enzolu.invest.analytics.policy.CashBelowMinimum
import ru.enzolu.invest.analytics.policy.CorporateIssuerBreach
import ru.enzolu.invest.analytics.policy.DrawdownAlert
import ru.enzolu.invest.analytics.policy.FloaterShareBreach
import ru.enzolu.invest.analytics.policy.ForbiddenFeatureHeld
import ru.enzolu.invest.analytics.policy.IlliquidHeld
import ru.enzolu.invest.analytics.policy.LimitBreach
import ru.enzolu.invest.analytics.policy.LimitKey
import ru.enzolu.invest.analytics.policy.PolicyDeviation
import ru.enzolu.invest.analytics.policy.QualifiedOnlyHeld
import ru.enzolu.invest.analytics.policy.RatingBelowMinimum
import ru.enzolu.invest.analytics.policy.RatingUnknownHeld
import ru.enzolu.invest.domain.instrument.InstrumentUid

/** Central policy wording; callers provide local subject/ticker resolution without exposing storage identities. */
internal object PolicyDeviationText {
    internal fun render(
        value: PolicyDeviation,
        subject: (String) -> String,
        ticker: (InstrumentUid) -> String,
        issuerGroup: (String) -> String = { it },
    ): String = when (value) {
        is AllocationBreach -> "⚠️ Доля класса «${escapeHtml(Labels.policyAssetClass(value.assetClass).lowercase())}» " +
            "${RuFormat.percent(value.actual)} вне диапазона цели " +
            "${RuFormat.number(value.band.target.toPercent(), 0)} % ± ${RuFormat.number(value.band.band.toPercent(), 0)}"
        is LimitBreach -> {
            val label = when (value.limit.key) {
                LimitKey.POSITION_SHARE -> "позиция"
                LimitKey.ISSUER_SHARE -> "эмитент"
                LimitKey.SECTOR_SHARE -> "сектор"
                LimitKey.FACTOR_SHARE -> "фактор ${value.limit.tag?.let(Labels::factor) ?: ""}".trim()
                LimitKey.TRANCHE_SHARE_OF_CASH -> "транш от денег"
            }
            val plainSubject = if (value.limit.key == LimitKey.FACTOR_SHARE) "" else " ${escapeHtml(subject(value.subject))}"
            "⚠️ $label$plainSubject: ${RuFormat.percent(value.actual)}, " +
                "${if (value.level == BreachLevel.SOFT) "мягкий" else "жёсткий"} лимит"
        }
        is CashBelowMinimum -> "⚠️ Доля денег ${RuFormat.percent(value.actual)} ниже минимума ${RuFormat.percent(value.minimum)}"
        is DrawdownAlert -> "⚠️ Просадка ${RuFormat.percent(value.current)} достигла порога ${RuFormat.percent(value.threshold)}"
        is ForbiddenFeatureHeld -> "⚠️ ${safeLabel(ticker(value.uid))}: запрещённая характеристика ${value.feature.key}"
        is RatingUnknownHeld -> "⚠️ ${safeLabel(ticker(value.uid))}: рейтинг неизвестен"
        is RatingBelowMinimum -> "⚠️ ${safeLabel(ticker(value.uid))}: рейтинг ${value.rating.grade} ниже минимума ${value.minimum.grade}"
        is FloaterShareBreach -> "⚠️ Доля флоатеров ${RuFormat.percent(value.actual)} выше лимита ${RuFormat.percent(value.maximum)}"
        is CorporateIssuerBreach -> "⚠️ Эмитент ${escapeHtml(issuerGroup(value.issuerGroup))}: ${RuFormat.percent(value.actual)} выше лимита ${RuFormat.percent(value.maximum)}"
        is IlliquidHeld -> "⚠️ ${safeLabel(ticker(value.uid))}: ликвидность ${value.averageTradedValue?.let { RuFormat.number(it, 0) } ?: "нет данных"}, " +
            "минимум ${RuFormat.number(value.minimum, 0)} ₽"
        is QualifiedOnlyHeld -> "⚠️ ${safeLabel(ticker(value.uid))} доступен только квалифицированным инвесторам"
    }

    private fun safeLabel(value: String): String {
        val plain = buildString(value.length) {
            value.forEach { character ->
                if (character == '\n' || character == '\r' || Character.getType(character) == Character.CONTROL.toInt()) append(' ')
                else append(character)
            }
        }.trim()
        val bounded = if (plain.length <= 96) plain else plain.substring(0, if (Character.isHighSurrogate(plain[95])) 95 else 96) + "…"
        return escapeHtml(bounded)
    }
}
