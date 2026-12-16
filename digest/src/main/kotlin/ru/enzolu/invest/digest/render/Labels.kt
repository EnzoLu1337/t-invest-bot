package ru.enzolu.invest.digest.render

import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.analytics.portfolio.AllocationCalculator
import ru.enzolu.invest.analytics.portfolio.EventKind

/** Russian labels for allocation keys and bond events; unknown keys are shown as they are. */
internal object Labels {

    private val CLASSES = mapOf(
        "SHARE" to "Акции", "BOND" to "Облигации", "ETF" to "Фонды", "CURRENCY" to "Валюта",
    )

    /** T-Invest sector codes (lowercase, as stored in `instrument.sector`). */
    private val SECTORS = mapOf(
        "financial" to "финансы", "government" to "госбумаги", "it" to "ИТ", "energy" to "энергетика",
        "materials" to "сырьё", "industrials" to "промышленность", "consumer" to "потребительский",
        "health_care" to "здравоохранение", "telecom" to "телеком", "utilities" to "электроэнергетика",
        "real_estate" to "недвижимость", "municipal" to "муниципальные", "other" to "прочее",
    )

    fun assetClass(key: String): String = common(key) ?: CLASSES[key] ?: key

    fun sector(key: String): String = common(key) ?: SECTORS[key] ?: key

    fun event(kind: EventKind): String = when (kind) {
        EventKind.COUPON -> "купон"
        EventKind.AMORTIZATION -> "амортизация"
        EventKind.MATURITY -> "погашение"
        EventKind.OFFER -> "оферта"
    }

    private fun common(key: String): String? = when (key) {
        AllocationCalculator.CASH -> "Деньги"
        AllocationCalculator.UNKNOWN -> "не указан"
        else -> null
    }

    fun policyAssetClass(assetClass: AssetClass): String = when (assetClass) {
        AssetClass.SHARES -> "акции"
        AssetClass.BONDS -> "облигации"
        AssetClass.FUNDS -> "фонды"
        AssetClass.CASH -> "деньги"
    }

    fun factor(tag: FactorTag): String = when (tag) {
        FactorTag.BANKS -> "финансовый сектор"
        FactorTag.RATE_SENSITIVE -> "чувствительные к ставке"
        FactorTag.EXPORTERS -> "экспортёры"
        FactorTag.OIL_EXPORTERS -> "нефтеэкспортёры"
    }
}
