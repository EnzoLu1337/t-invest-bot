package ru.enzolu.invest.domain.policy

import java.math.BigDecimal
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio

enum class PolicyStatus { DRAFT, APPROVED }
enum class RiskProfile { CONSERVATIVE, MODERATE, AGGRESSIVE }
enum class AssetClass { SHARES, BONDS, FUNDS, CASH }
enum class TradeSide { BUY, SELL }
enum class Confidence { LOW, MEDIUM, HIGH }
enum class FactorTag(val key: String) {
    BANKS("banks"), RATE_SENSITIVE("rate_sensitive"), EXPORTERS("exporters"), OIL_EXPORTERS("oil_exporters"),
}

// Policy vocabulary is intentionally separate from the smaller T-API BondFlag set.
enum class BondFeature(val key: String) {
    FLOATING("floating"), AMORTIZING("amortizing"), PERPETUAL("perpetual"), SUBORDINATED("subordinated"),
    STRUCTURED("structured"), SECURITIZED("securitized"), DEFAULTED("defaulted"),
}

enum class ThesisReviewEvent(val key: String) {
    REPORT("report"), DIVIDEND_CHANGE("dividend_change"), INVALIDATION("invalidation"), REVIEW_DUE("review_due"),
}

enum class RebalancingMethod { CONTRIBUTIONS_FIRST }
enum class RebalancingTrigger { BAND_BREACH }

data class Band(val target: Ratio, val band: Ratio) {
    init {
        require(target >= Ratio.ZERO && target <= Ratio(BigDecimal.ONE))
        require(band >= Ratio.ZERO)
    }
}

data class LimitLevels(val soft: Ratio, val hard: Ratio) {
    init {
        require(soft > Ratio.ZERO && soft <= hard && hard <= Ratio(BigDecimal.ONE))
    }
}

data class Contributions(val monthlyRub: BigDecimal, val dayOfMonth: Int)
data class Rebalancing(val method: RebalancingMethod, val trigger: RebalancingTrigger)
data class Strategic(
    val horizonYears: Int,
    val riskProfile: RiskProfile,
    val contributions: Contributions,
    val allocation: Map<AssetClass, Band>,
    val maxDrawdownAlert: Ratio,
    val rebalancing: Rebalancing,
)

data class LiquidityLimits(val sharesMinAvgDailyValueRub: BigDecimal, val bondsMinAvgDailyValueRub: BigDecimal)
data class CreditLimits(
    val corporateMinRating: CreditRating,
    val forbidden: Set<BondFeature>,
    val maxFloaterShareOfBonds: Ratio,
    val maxCorporateIssuerShare: Ratio,
)

data class Limits(
    val positionShare: LimitLevels,
    val issuerShare: LimitLevels,
    val sectorShare: LimitLevels,
    val factorShare: Map<FactorTag, LimitLevels>,
    val trancheShareOfCash: LimitLevels,
    val minCashShareAfterPlan: Ratio,
    val liquidity: LiquidityLimits,
    val credit: CreditLimits,
    val commissionRate: Ratio,
)

data class StagedBuying(val tranches: Int, val minDaysBetweenBuys: Int)
data class PreCatalystBuy(val allowed: Boolean, val minConfidence: Confidence)
data class AveragingDown(
    val allowed: Boolean,
    val minLossFromAvgPrice: Ratio,
    val thesisConfirmedWithinDays: Int,
    val maxTimesPerPosition: Int,
)

data class Tactical(
    val minConfidence: Map<TradeSide, Confidence>,
    val stagedBuying: StagedBuying,
    val buyOnDipsDrawdownFrom20dHigh: Ratio,
    val preCatalystBuy: PreCatalystBuy,
    val averagingDown: AveragingDown,
    val thesisReviewOn: Set<ThesisReviewEvent>,
)

data class Universe(
    val qualifiedInvestor: Boolean,
    val shares: String,
    val bonds: Set<String>,
    val funds: Boolean,
    val currencies: Set<CurrencyCode>,
    val maxNewCandidatesPerWeek: Int,
    val maxNewIdeasPerDigest: Int,
    val candidateCooldownDays: Int,
    val exclude: Set<String>,
)

data class InvestmentPolicy(
    val status: PolicyStatus,
    val strategic: Strategic,
    val limits: Limits,
    val tactical: Tactical,
    val universe: Universe,
    val rules: List<String>,
)
