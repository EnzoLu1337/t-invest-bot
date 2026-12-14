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
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.MoexMarket

/** Resolve policy subjects against this account's instruments, never exposing fallback storage keys. */
internal class PolicyDeviationText(private val analysis: AccountAnalysis) {
    private val instruments = analysis.sync.instruments

    fun render(value: PolicyDeviation): String = when (value) {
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
            val plainSubject = when (value.limit.key) {
                LimitKey.FACTOR_SHARE -> ""
                LimitKey.POSITION_SHARE -> " ${safeLabel(code(value.subject) ?: UNKNOWN_INSTRUMENT)}"
                LimitKey.ISSUER_SHARE -> " ${issuerLabel(value.subject)}"
                else -> " ${safeLabel(value.subject)}"
            }
            "⚠️ $label$plainSubject: ${RuFormat.percent(value.actual)}, " +
                "${if (value.level == BreachLevel.SOFT) "мягкий" else "жёсткий"} лимит"
        }
        is CashBelowMinimum -> "⚠️ Доля денег ${RuFormat.percent(value.actual)} ниже минимума ${RuFormat.percent(value.minimum)}"
        is DrawdownAlert -> "⚠️ Просадка ${RuFormat.percentValue(value.current.toPercent())} достигла порога ${RuFormat.percent(value.threshold)}" +
            if (analysis.comparison?.recovered == true) " (по восстановленной истории)" else ""
        is ForbiddenFeatureHeld -> "⚠️ ${instrumentLabel(value.uid)}: запрещённая характеристика ${value.feature.key}"
        is RatingUnknownHeld -> if (value.uid in analysis.registryRatings) {
            "⚠️ ${instrumentLabel(value.uid)}: для политики рейтинг не подтверждён"
        } else "⚠️ ${instrumentLabel(value.uid)}: рейтинг неизвестен"
        is RatingBelowMinimum -> "⚠️ ${instrumentLabel(value.uid)}: рейтинг ${value.rating.grade} ниже минимума ${value.minimum.grade}"
        is FloaterShareBreach -> "⚠️ Доля флоатеров ${RuFormat.percent(value.actual)} выше лимита ${RuFormat.percent(value.maximum)}"
        is CorporateIssuerBreach -> "⚠️ Эмитент ${issuerLabel(value.issuerGroup, corporateOnly = true)}: " +
            "${RuFormat.percent(value.actual)} выше лимита ${RuFormat.percent(value.maximum)}"
        is IlliquidHeld -> {
            val board = instruments[value.uid]?.classCode
            val turnover = value.averageTradedValue
            val liquidity = when {
                turnover != null -> "${RuFormat.number(turnover, 0)} ₽"
                !board.isNullOrBlank() && MoexMarket.ofBoard(board) == null ->
                    "неизвестна (нет данных об обороте на ${safeLabel(board)})"
                else -> "неизвестна (недостаточно данных об обороте)"
            }
            "⚠️ ${instrumentLabel(value.uid)}: ликвидность $liquidity, минимум ${RuFormat.number(value.minimum, 0)} ₽"
        }
        is QualifiedOnlyHeld -> "⚠️ ${instrumentLabel(value.uid)} доступен только квалифицированным инвесторам"
    }

    fun instrumentLabel(uid: InstrumentUid): String = safeLabel(instruments[uid]?.ticker ?: UNKNOWN_INSTRUMENT)

    private fun code(rawUid: String): String? =
        rawUid.takeIf { it.isNotBlank() }?.let { instruments[InstrumentUid(it)]?.ticker }

    private fun issuerLabel(group: String, corporateOnly: Boolean = false): String {
        if (group.startsWith("uid:")) {
            val ticker = code(group.removePrefix("uid:"))
            return if (ticker.isNullOrBlank()) "(не определён)" else "(не определён, ${safeLabel(ticker)})"
        }
        if (group.any { !it.isDigit() }) return safeLabel(group)
        // A numeric key identifies the group, not a legal name. Show the holdings behind the warning.
        val members = analysis.profiles.values.mapNotNull { profile ->
            if (profile.issuerGroup.value != group || profile.uid in analysis.policy?.unvalued.orEmpty()) return@mapNotNull null
            val instrument = instruments[profile.uid] ?: return@mapNotNull null
            when (instrument.type) {
                InstrumentType.BOND -> instrument.takeUnless { profile.governmentBond }
                InstrumentType.SHARE -> instrument.takeUnless { corporateOnly }
                else -> null
            }
        }
        if (members.isEmpty()) return "(название недоступно)"
        val single = members.singleOrNull()
        if (single != null) {
            val kind = if (single.type == InstrumentType.BOND) "выпуск" else "акция"
            return "($kind: ${safeLabel(single.name)}, ${safeLabel(single.ticker)})"
        }
        val codes = members.map { it.ticker }.distinct().sorted().joinToString(", ")
        return "(бумаги: ${safeLabel(codes)})"
    }

    private companion object {
        const val UNKNOWN_INSTRUMENT = "неизвестный инструмент"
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
