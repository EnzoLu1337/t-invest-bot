package ru.enzolu.invest.digest.policy

import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.representer.Representer
import org.yaml.snakeyaml.resolver.Resolver
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.AveragingDown
import ru.enzolu.invest.domain.policy.Band
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.Contributions
import ru.enzolu.invest.domain.policy.CreditLimits
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.LimitLevels
import ru.enzolu.invest.domain.policy.Limits
import ru.enzolu.invest.domain.policy.LiquidityLimits
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.PreCatalystBuy
import ru.enzolu.invest.domain.policy.Rebalancing
import ru.enzolu.invest.domain.policy.RebalancingMethod
import ru.enzolu.invest.domain.policy.RebalancingTrigger
import ru.enzolu.invest.domain.policy.RiskProfile
import ru.enzolu.invest.domain.policy.StagedBuying
import ru.enzolu.invest.domain.policy.Strategic
import ru.enzolu.invest.domain.policy.Tactical
import ru.enzolu.invest.domain.policy.ThesisReviewEvent
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.policy.Universe

sealed interface PolicyLoad {
    data class Loaded(val policy: InvestmentPolicy) : PolicyLoad
    data class Missing(val path: String) : PolicyLoad
    data class Invalid(val errors: List<String>) : PolicyLoad
}

fun interface PolicySource { fun load(): PolicyLoad }

class FilePolicySource(private val path: Path) : PolicySource {
    override fun load(): PolicyLoad = if (!Files.exists(path)) {
        PolicyLoad.Missing(path.toString())
    } else {
        try {
            PolicyParser.parse(Files.readString(path))
        } catch (_: Exception) {
            PolicyLoad.Invalid(listOf("Не удалось прочитать файл политики: ${path.fileName}"))
        }
    }
}

object PolicyParser {
    fun parse(yaml: String): PolicyLoad {
        val r = PolicyReader()
        val parsed = try {
            StringYaml.load(yaml)
        } catch (_: Exception) {
            return PolicyLoad.Invalid(listOf("YAML: ошибка синтаксиса"))
        }
        val root = r.obj(parsed, "", setOf("status", "strategic", "limits", "tactical", "universe", "rules"))
        val status = r.enumValue(r.required(root, "status", "status"), "status", PolicyStatus.entries.toTypedArray(), PolicyStatus.DRAFT)

        val strategic = r.obj(r.required(root, "strategic", "strategic"), "strategic",
            setOf("horizon_years", "risk_profile", "contributions", "allocation", "max_drawdown_alert", "rebalancing"))
        val contributionsMap = r.child(strategic, "contributions", "strategic.contributions", setOf("monthly_rub", "day_of_month"))
        val allocationMap = r.child(strategic, "allocation", "strategic.allocation", AssetClass.entries.map { it.name.lowercase() }.toSet())
        val allocation = AssetClass.entries.associateWith { asset ->
            val path = "strategic.allocation.${asset.name.lowercase()}"
            val map = r.obj(r.required(allocationMap, asset.name.lowercase(), path), path, setOf("target", "band"))
            Band(r.ratio(map, "target", "$path.target"), r.ratio(map, "band", "$path.band"))
        }
        val rebalanceMap = r.child(strategic, "rebalancing", "strategic.rebalancing", setOf("method", "trigger"))
        val strategicValue = Strategic(
            horizonYears = r.int(strategic, "horizon_years", "strategic.horizon_years", 1, 1),
            riskProfile = r.enumField(strategic, "risk_profile", "strategic.risk_profile", RiskProfile.entries.toTypedArray(), RiskProfile.MODERATE),
            contributions = Contributions(
                r.decimal(contributionsMap, "monthly_rub", "strategic.contributions.monthly_rub", BigDecimal.ONE, positive = true),
                r.int(contributionsMap, "day_of_month", "strategic.contributions.day_of_month", 1, 1, 31),
            ),
            allocation = allocation,
            maxDrawdownAlert = r.ratio(strategic, "max_drawdown_alert", "strategic.max_drawdown_alert"),
            rebalancing = Rebalancing(
                r.enumField(rebalanceMap, "method", "strategic.rebalancing.method", RebalancingMethod.entries.toTypedArray(), RebalancingMethod.CONTRIBUTIONS_FIRST),
                r.enumField(rebalanceMap, "trigger", "strategic.rebalancing.trigger", RebalancingTrigger.entries.toTypedArray(), RebalancingTrigger.BAND_BREACH),
            ),
        )
        if (allocation.values.fold(BigDecimal.ZERO) { sum, band -> sum + band.target.value }.compareTo(BigDecimal.ONE) != 0) {
            r.error("strategic.allocation: целевые доли должны в сумме равняться 1")
        }

        val limitsMap = r.obj(r.required(root, "limits", "limits"), "limits", setOf(
            "position_share", "issuer_share", "sector_share", "factor_share", "tranche_share_of_cash",
            "min_cash_share_after_plan", "liquidity", "credit", "commission_rate",
        ))
        val levels = { key: String -> r.levels(limitsMap, key, "limits.$key") }
        val factorMap = r.child(limitsMap, "factor_share", "limits.factor_share", FactorTag.entries.map { it.key }.toSet())
        val factorLevels = FactorTag.entries.mapNotNull { tag ->
            if (!factorMap.containsKey(tag.key)) null else tag to r.levels(factorMap, tag.key, "limits.factor_share.${tag.key}")
        }.toMap()
        val liquidityMap = r.child(limitsMap, "liquidity", "limits.liquidity", setOf("shares_min_avg_daily_value_rub", "bonds_min_avg_daily_value_rub"))
        val creditMap = r.child(limitsMap, "credit", "limits.credit", setOf(
            "corporate_min_rating", "forbidden", "max_floater_share_of_bonds", "max_corporate_issuer_share",
        ))
        val minRatingText = r.text(creditMap, "corporate_min_rating", "limits.credit.corporate_min_rating", "A-")
        val minRating = CreditRating.parse(minRatingText) ?: CreditRating.parse("A-")!!.also {
            r.error("limits.credit.corporate_min_rating: неизвестный рейтинг '$minRatingText'")
        }
        val forbidden = r.enumSet(creditMap, "forbidden", "limits.credit.forbidden", BondFeature.entries.toTypedArray())
        val limitsValue = Limits(
            positionShare = levels("position_share"), issuerShare = levels("issuer_share"), sectorShare = levels("sector_share"),
            factorShare = factorLevels, trancheShareOfCash = levels("tranche_share_of_cash"),
            minCashShareAfterPlan = r.ratio(limitsMap, "min_cash_share_after_plan", "limits.min_cash_share_after_plan"),
            liquidity = LiquidityLimits(
                r.decimal(liquidityMap, "shares_min_avg_daily_value_rub", "limits.liquidity.shares_min_avg_daily_value_rub", BigDecimal.ONE, positive = true),
                r.decimal(liquidityMap, "bonds_min_avg_daily_value_rub", "limits.liquidity.bonds_min_avg_daily_value_rub", BigDecimal.ONE, positive = true),
            ),
            credit = CreditLimits(
                minRating, forbidden,
                r.ratio(creditMap, "max_floater_share_of_bonds", "limits.credit.max_floater_share_of_bonds"),
                r.ratio(creditMap, "max_corporate_issuer_share", "limits.credit.max_corporate_issuer_share"),
            ),
            commissionRate = r.ratio(limitsMap, "commission_rate", "limits.commission_rate"),
        )

        val tacticalMap = r.obj(r.required(root, "tactical", "tactical"), "tactical", setOf(
            "min_confidence", "staged_buying", "buy_on_dips", "pre_catalyst_buy", "averaging_down", "thesis_review",
        ))
        val confidenceMap = r.child(tacticalMap, "min_confidence", "tactical.min_confidence", setOf("BUY", "SELL"))
        val minConfidence = TradeSide.entries.associateWith { side ->
            r.enumValue(r.required(confidenceMap, side.name, "tactical.min_confidence.${side.name}"),
                "tactical.min_confidence.${side.name}", Confidence.entries.toTypedArray(), Confidence.MEDIUM)
        }
        val stagedMap = r.child(tacticalMap, "staged_buying", "tactical.staged_buying", setOf("tranches", "min_days_between_buys"))
        val dipsMap = r.child(tacticalMap, "buy_on_dips", "tactical.buy_on_dips", setOf("drawdown_from_20d_high"))
        val catalystMap = r.child(tacticalMap, "pre_catalyst_buy", "tactical.pre_catalyst_buy", setOf("allowed", "min_confidence"))
        val averagingMap = r.child(tacticalMap, "averaging_down", "tactical.averaging_down", setOf(
            "allowed", "min_loss_from_avg_price", "thesis_confirmed_within_days", "max_times_per_position",
        ))
        val thesisMap = r.child(tacticalMap, "thesis_review", "tactical.thesis_review", setOf("on"))
        val tacticalValue = Tactical(
            minConfidence,
            StagedBuying(
                r.int(stagedMap, "tranches", "tactical.staged_buying.tranches", 1, 1),
                r.int(stagedMap, "min_days_between_buys", "tactical.staged_buying.min_days_between_buys", 1, 1),
            ),
            r.ratio(dipsMap, "drawdown_from_20d_high", "tactical.buy_on_dips.drawdown_from_20d_high"),
            PreCatalystBuy(
                r.bool(catalystMap, "allowed", "tactical.pre_catalyst_buy.allowed", false),
                r.enumField(catalystMap, "min_confidence", "tactical.pre_catalyst_buy.min_confidence", Confidence.entries.toTypedArray(), Confidence.HIGH),
            ),
            AveragingDown(
                r.bool(averagingMap, "allowed", "tactical.averaging_down.allowed", false),
                r.ratio(averagingMap, "min_loss_from_avg_price", "tactical.averaging_down.min_loss_from_avg_price"),
                r.int(averagingMap, "thesis_confirmed_within_days", "tactical.averaging_down.thesis_confirmed_within_days", 1, 1),
                r.int(averagingMap, "max_times_per_position", "tactical.averaging_down.max_times_per_position", 1, 1),
            ),
            r.enumSet(thesisMap, "on", "tactical.thesis_review.on", ThesisReviewEvent.entries.toTypedArray()),
        )

        val universeMap = r.obj(r.required(root, "universe", "universe"), "universe", setOf(
            "qualified_investor", "shares", "bonds", "funds", "currencies", "max_new_candidates_per_week",
            "max_new_ideas_per_digest", "candidate_cooldown_days", "exclude",
        ))
        val universeValue = Universe(
            r.bool(universeMap, "qualified_investor", "universe.qualified_investor", false),
            r.text(universeMap, "shares", "universe.shares", "MOEXBMI"),
            r.stringSet(universeMap, "bonds", "universe.bonds"),
            r.bool(universeMap, "funds", "universe.funds", false),
            r.currencySet(universeMap, "currencies", "universe.currencies"),
            r.int(universeMap, "max_new_candidates_per_week", "universe.max_new_candidates_per_week", 1, 1),
            r.int(universeMap, "max_new_ideas_per_digest", "universe.max_new_ideas_per_digest", 1, 1),
            r.int(universeMap, "candidate_cooldown_days", "universe.candidate_cooldown_days", 1, 1),
            r.stringSet(universeMap, "exclude", "universe.exclude", optional = true),
        )
        val rules = r.stringList(r.required(root, "rules", "rules"), "rules")
        if (r.errors.isNotEmpty()) return PolicyLoad.Invalid(r.errors.toList())
        return PolicyLoad.Loaded(InvestmentPolicy(status, strategicValue, limitsValue, tacticalValue, universeValue, rules))
    }
}

internal object StringYaml {
    private class StringOnlyResolver : Resolver() {
        override fun addImplicitResolvers() = Unit
    }

    fun load(source: String): Any? {
        val options = LoaderOptions().apply { isAllowDuplicateKeys = false; maxAliasesForCollections = 0 }
        val dumper = DumperOptions()
        val yaml = Yaml(SafeConstructor(options), Representer(dumper), dumper, options, StringOnlyResolver())
        return yaml.load<Any?>(source)
    }
}

private class PolicyReader {
    val errors = mutableListOf<String>()

    fun error(message: String) { errors += message }

    fun obj(value: Any?, path: String, keys: Set<String>): Map<String, Any?> {
        if (value !is Map<*, *>) {
            error("${path.ifEmpty { "policy" }}: ожидается объект")
            return emptyMap()
        }
        val result = linkedMapOf<String, Any?>()
        value.forEach { (key, child) ->
            if (key !is String) error("${path.ifEmpty { "policy" }}: ключ должен быть строкой")
            else if (key !in keys) error("${join(path, key)}: неизвестный параметр")
            else result[key] = child
        }
        return result
    }

    fun child(parent: Map<String, Any?>, key: String, path: String, keys: Set<String>): Map<String, Any?> =
        obj(required(parent, key, path), path, keys)

    fun required(parent: Map<String, Any?>, key: String, path: String): Any? {
        if (!parent.containsKey(key)) error("$path: обязательное поле отсутствует")
        return parent[key]
    }

    fun text(parent: Map<String, Any?>, key: String, path: String, fallback: String): String =
        textValue(required(parent, key, path), path, fallback)

    private fun textValue(value: Any?, path: String, fallback: String): String =
        if (value is String) value else fallback.also { error("$path: ожидается строка") }

    fun decimal(
        parent: Map<String, Any?>, key: String, path: String, fallback: BigDecimal,
        min: BigDecimal? = null, max: BigDecimal? = null, positive: Boolean = false,
    ): BigDecimal {
        val raw = required(parent, key, path)
        val value = if (raw is String) runCatching { BigDecimal(raw) }.getOrNull() else null
        if (value == null) return fallback.also { error("$path: ожидается десятичное число") }
        if (positive && value.signum() <= 0 || min != null && value < min || max != null && value > max) {
            error("$path: значение вне допустимого диапазона")
            return fallback
        }
        return value
    }

    fun ratio(parent: Map<String, Any?>, key: String, path: String): Ratio =
        Ratio(decimal(parent, key, path, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE))

    fun int(parent: Map<String, Any?>, key: String, path: String, fallback: Int, min: Int, max: Int = Int.MAX_VALUE): Int {
        val raw = required(parent, key, path)
        val value = if (raw is String) raw.toIntOrNull() else null
        if (value == null) return fallback.also { error("$path: ожидается целое число") }
        if (value !in min..max) return fallback.also { error("$path: значение вне допустимого диапазона") }
        return value
    }

    fun bool(parent: Map<String, Any?>, key: String, path: String, fallback: Boolean): Boolean {
        val raw = required(parent, key, path)
        return when (raw) {
            "true" -> true
            "false" -> false
            else -> fallback.also { error("$path: ожидается true или false") }
        }
    }

    fun <T : Enum<T>> enumField(parent: Map<String, Any?>, key: String, path: String, values: Array<T>, fallback: T): T =
        enumValue(required(parent, key, path), path, values, fallback)

    fun <T : Enum<T>> enumValue(value: Any?, path: String, values: Array<T>, fallback: T): T {
        val raw = value as? String
        val parsed = raw?.let { text -> values.firstOrNull { it.name.equals(text, ignoreCase = true) } }
        return parsed ?: fallback.also { error("$path: неизвестное значение '$raw'") }
    }

    fun levels(parent: Map<String, Any?>, key: String, path: String): LimitLevels {
        val map = child(parent, key, path, setOf("soft", "hard"))
        val soft = ratio(map, "soft", "$path.soft")
        val hard = ratio(map, "hard", "$path.hard")
        if (soft <= Ratio.ZERO || soft > hard) error("$path: требуется 0 < soft <= hard <= 1")
        return if (soft <= Ratio.ZERO || soft > hard) LimitLevels(Ratio(BigDecimal("0.01")), Ratio(BigDecimal("0.01")))
        else LimitLevels(soft, hard)
    }

    fun <T : Enum<T>> enumSet(parent: Map<String, Any?>, key: String, path: String, values: Array<T>): Set<T> {
        val raw = required(parent, key, path)
        if (raw !is List<*>) return emptySet<T>().also { error("$path: ожидается список") }
        return raw.mapIndexedNotNull { index, item -> enumValue(item, "$path[$index]", values, values.first()) }.toSet()
    }

    fun stringList(raw: Any?, path: String): List<String> {
        if (raw !is List<*>) return emptyList<String>().also { error("$path: ожидается список строк") }
        return raw.mapIndexedNotNull { index, item ->
            if (item is String) item else null.also { error("$path[$index]: ожидается строка") }
        }
    }

    fun stringSet(parent: Map<String, Any?>, key: String, path: String, optional: Boolean = false): Set<String> {
        if (optional && !parent.containsKey(key)) return emptySet()
        return stringList(required(parent, key, path), path).toSet()
    }

    fun currencySet(parent: Map<String, Any?>, key: String, path: String): Set<CurrencyCode> =
        stringList(required(parent, key, path), path).mapIndexedNotNull { index, raw ->
            try { CurrencyCode.of(raw) } catch (_: IllegalArgumentException) {
                error("$path[$index]: требуется код валюты из 3 букв")
                null
            }
        }.toSet()

    private fun join(path: String, child: String) = if (path.isEmpty()) child else "$path.$child"
}
