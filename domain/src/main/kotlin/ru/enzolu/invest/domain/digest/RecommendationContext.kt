package ru.enzolu.invest.domain.digest

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.policy.RiskProfile
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.ShadowOrderStatus

/** Availability is explicit so a provider never has to interpret an omitted field as zero. */
enum class ContextAvailability { DISABLED, NO_ACCOUNT, FRESH, STALE, UNAVAILABLE, INCOMPLETE }

data class ContextMoney(val amount: BigDecimal, val currency: CurrencyCode) {
    init { require(amount.scale() <= 9) }
}

data class SandboxPositionContext(
    val instrumentRef: String,
    val quantity: BigDecimal,
    val marketValue: ContextMoney?,
    val averagePrice: ContextMoney?,
    val costBasisComplete: Boolean,
)

data class SandboxExecutionContext(
    val recommendationRunId: Long,
    val instrumentRef: String,
    val side: TradeSide,
    val requestedLots: Long,
    val executedLots: Long,
    val status: ShadowOrderStatus,
    val fillRatio: BigDecimal?,
    val adverseSlippage: BigDecimal?,
    val ageDays: Long,
)

data class SandboxRecommendationContext(
    val state: ContextAvailability = ContextAvailability.DISABLED,
    val ageDays: Long? = null,
    val total: ContextMoney? = null,
    val cash: ContextMoney? = null,
    val positions: List<SandboxPositionContext> = emptyList(),
    val executions: List<SandboxExecutionContext> = emptyList(),
)

data class RecommendationOutcomeContext(
    val instrumentRef: String,
    val action: Advice,
    val status: String,
    val version: Int,
    val horizonDays: Int,
    val confidence: Confidence?,
    val validUntil: LocalDate,
    val triggered: Boolean,
    val closed: Boolean,
    val executedQuantity: BigDecimal? = null,
    val averagePriceRub: BigDecimal? = null,
    val closeReason: CloseReason? = null,
)

data class LiquidityContext(
    val sharesMinAvgDailyValueRub: BigDecimal,
    val bondsMinAvgDailyValueRub: BigDecimal,
)

data class PolicyBlockContext(
    val accountRef: String?,
    val instrumentRef: String?,
    val code: String,
)

data class CorporateEventContext(
    val accountRef: String,
    val instrumentRef: String?,
    val role: String,
    val date: LocalDate?,
    val values: Map<String, String>,
)

data class IssuerReportContext(
    val instrumentRef: String,
    val facts: List<Fact>,
)

/** Structured local context for recommendation generation. Never contains raw news or provider text. */
data class RecommendationContext(
    val sandbox: SandboxRecommendationContext = SandboxRecommendationContext(),
    val outcomes: List<RecommendationOutcomeContext> = emptyList(),
    val riskProfile: RiskProfile? = null,
    val horizonYears: Int? = null,
    val monthlyContributionRub: BigDecimal? = null,
    val contributionDay: Int? = null,
    val liquidity: LiquidityContext? = null,
    val corporateEvents: List<CorporateEventContext> = emptyList(),
    val issuerReports: List<IssuerReportContext> = emptyList(),
    val policyBlocks: List<PolicyBlockContext> = emptyList(),
)
