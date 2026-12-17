package ru.enzolu.invest.digest.render

import ru.enzolu.invest.analytics.policy.PolicyCheck
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.profile.FactorTags
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.domain.port.FundNeed
import ru.enzolu.invest.domain.port.FundScreen

internal class FundIdeas(private val policy: InvestmentPolicy, state: PortfolioState, private val iis: Boolean) {
    private val factors = PolicyCheck.factorExposure(state)
    val need: FundNeed? = run {
        val value = state.holdings.filter { it.type == InstrumentType.ETF }.sumOf { it.valueRub }
        val allocation = policy.strategic.allocation
        val band = allocation.getValue(AssetClass.FUNDS)
        when {
            !policy.universe.funds -> null
            value < state.totalRub * (band.target.value - band.band.value) -> FundNeed.UNDERWEIGHT
            value < state.totalRub * band.target.value && state.cashRub > state.totalRub *
                allocation.getValue(AssetClass.CASH).target.value -> FundNeed.EXCESS_CASH
            else -> null
        }
    }

    fun allowed(item: FundCandidate, overrideTags: Set<FactorTag>?): Boolean {
        val listing = item.listing
        if (iis && !listing.forIis || listing.qualifiedOnly && !policy.universe.qualifiedInvestor ||
            item.turnover < policy.limits.liquidity.sharesMinAvgDailyValueRub) return false
        val tags = overrideTags ?: FactorTags.forFund(listing.sector, listing.focus)
        return tags.none { tag ->
            policy.limits.factorShare[tag]?.let { (factors[tag] ?: Ratio.ZERO) >= it.hard } == true
        }
    }

    fun render(saved: FundScreen?, items: List<FundCandidate>) = buildString {
        append("<b>Фонды</b> · ")
        append(when (need) {
            FundNeed.UNDERWEIGHT -> "Доля ниже нижней границы."
            FundNeed.EXCESS_CASH -> "Денег больше цели, доля фондов ниже цели."
            null -> "Сейчас нет потребности в новых фондах."
        })
        if (need == null || saved == null) return@buildString
        append("\nТорги на ${RuFormat.date(saved.asOf)} · проверено ${saved.checked} из ${saved.members}.")
        if (items.isEmpty()) append("\nПодходящих новых фондов нет.")
        for (row in items) {
            append("\n\n<b>${safeText(row.listing.ticker)}</b> · ${row.score} из 3 баллов")
            if (row.listing.name.isNotBlank()) append("\n${safeText(row.listing.name.take(100))}")
            append("\nСредний оборот за 20 сессий · ${RuFormat.number(row.turnover, 0)} ₽")
            append("\nФиксированная комиссия ")
            append(when {
                row.listing.fee == null -> "неизвестна"
                saved.medianFee == null -> "указана, данных для сравнения мало"
                row.lowerFee -> "ниже медианы"
                else -> "на уровне медианы или выше"
            })
        }
    }
}
