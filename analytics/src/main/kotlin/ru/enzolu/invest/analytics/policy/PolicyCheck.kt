package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.*

enum class LimitKey(val key: String) {
    POSITION_SHARE("position_share"), ISSUER_SHARE("issuer_share"), SECTOR_SHARE("sector_share"),
    FACTOR_SHARE("factor_share"), TRANCHE_SHARE_OF_CASH("tranche_share_of_cash"),
}
data class LimitRef(val key: LimitKey, val tag: FactorTag? = null)
enum class BreachLevel { SOFT, HARD }
sealed interface PolicyDeviation
data class AllocationBreach(val assetClass: AssetClass, val actual: Ratio, val band: Band) : PolicyDeviation
data class LimitBreach(val limit: LimitRef, val subject: String, val actual: Ratio, val levels: LimitLevels,
                      val level: BreachLevel) : PolicyDeviation
data class CashBelowMinimum(val actual: Ratio, val minimum: Ratio) : PolicyDeviation
data class DrawdownAlert(val current: Ratio, val threshold: Ratio) : PolicyDeviation
data class ForbiddenFeatureHeld(val uid: InstrumentUid, val feature: BondFeature) : PolicyDeviation
data class RatingUnknownHeld(val uid: InstrumentUid) : PolicyDeviation
data class RatingBelowMinimum(val uid: InstrumentUid, val rating: CreditRating, val minimum: CreditRating) : PolicyDeviation
data class FloaterShareBreach(val actual: Ratio, val maximum: Ratio) : PolicyDeviation
data class CorporateIssuerBreach(val issuerGroup: String, val actual: Ratio, val maximum: Ratio) : PolicyDeviation
data class IlliquidHeld(val uid: InstrumentUid, val averageTradedValue: BigDecimal?, val minimum: BigDecimal) : PolicyDeviation
data class QualifiedOnlyHeld(val uid: InstrumentUid) : PolicyDeviation

object PolicyCheck {
    fun check(policy: InvestmentPolicy, state: PortfolioState, currentDrawdown: Ratio?): List<PolicyDeviation> {
        val total = state.totalRub
        if (total.signum() <= 0) return emptyList()
        val result = mutableListOf<PolicyDeviation>()
        fun ratio(value: BigDecimal) = Ratio(value.divide(total, Ratio.SCALE, java.math.RoundingMode.HALF_EVEN))
        fun addLimit(key: LimitKey, tag: FactorTag? = null, subject: String, value: BigDecimal, levels: LimitLevels) {
            val actual = ratio(value)
            if (actual > levels.soft) result += LimitBreach(LimitRef(key, tag), subject, actual, levels,
                if (actual > levels.hard) BreachLevel.HARD else BreachLevel.SOFT)
        }

        AssetClass.entries.forEach { assetClass ->
            val invested = state.holdings.filter { assetClassOf(it.type) == assetClass }.fold(BigDecimal.ZERO) { a, h -> a + h.valueRub } +
                if (assetClass == AssetClass.CASH) state.cashRub else BigDecimal.ZERO
            val actual = ratio(invested)
            val band = policy.strategic.allocation.getValue(assetClass)
            if ((actual.value - band.target.value).abs() > band.band.value) result += AllocationBreach(assetClass, actual, band)
        }

        state.holdings.forEach { holding ->
            addLimit(LimitKey.POSITION_SHARE, subject = holding.uid.value, value = holding.valueRub, levels = policy.limits.positionShare)
        }
        issuerGroups(state).forEach { (issuer, holdings) ->
            addLimit(LimitKey.ISSUER_SHARE, subject = issuer, value = holdings.sumOf { it.valueRub }, levels = policy.limits.issuerShare)
        }
        state.holdings.filter { it.type == InstrumentType.SHARE || (it.type == InstrumentType.BOND && !it.profile.governmentBond) }
            .groupBy { it.profile.sector ?: "unknown" }.forEach { (sector, holdings) ->
                addLimit(LimitKey.SECTOR_SHARE, subject = sector, value = holdings.sumOf { it.valueRub }, levels = policy.limits.sectorShare)
            }
        policy.limits.factorShare.forEach { (tag, levels) ->
            val value = state.holdings.filter { tag in it.profile.tags }.sumOf { it.valueRub }
            addLimit(LimitKey.FACTOR_SHARE, tag, tag.key, value, levels)
        }

        val cashShare = ratio(state.cashRub)
        if (cashShare < policy.limits.minCashShareAfterPlan) {
            result += CashBelowMinimum(cashShare, policy.limits.minCashShareAfterPlan)
        }
        currentDrawdown?.takeIf { it.value <= policy.strategic.maxDrawdownAlert.value.negate() }
            ?.let { result += DrawdownAlert(it, policy.strategic.maxDrawdownAlert) }

        val bonds = state.holdings.filter { it.type == InstrumentType.BOND }
        val corporateBonds = bonds.filterNot { it.profile.governmentBond }
        corporateBonds.forEach { holding ->
            holding.profile.bondFeatures?.value.orEmpty().intersect(policy.limits.credit.forbidden)
                .forEach { result += ForbiddenFeatureHeld(holding.uid, it) }
            val rating = holding.profile.rating?.value?.rating
            when {
                rating == null -> result += RatingUnknownHeld(holding.uid)
                rating < policy.limits.credit.corporateMinRating -> result += RatingBelowMinimum(
                    holding.uid, rating, policy.limits.credit.corporateMinRating)
            }
        }
        val bondValue = bonds.sumOf { it.valueRub }
        if (bondValue.signum() > 0) {
            val floating = bonds.filter { BondFeature.FLOATING in it.profile.bondFeatures?.value.orEmpty() }.sumOf { it.valueRub }
            val share = Ratio(floating.divide(bondValue, Ratio.SCALE, java.math.RoundingMode.HALF_EVEN))
            if (share > policy.limits.credit.maxFloaterShareOfBonds) {
                result += FloaterShareBreach(share, policy.limits.credit.maxFloaterShareOfBonds)
            }
        }
        corporateBonds.groupBy { it.profile.issuerGroup.value }.forEach { (issuer, holdings) ->
            val share = ratio(holdings.sumOf { it.valueRub })
            if (share > policy.limits.credit.maxCorporateIssuerShare) {
                result += CorporateIssuerBreach(issuer, share, policy.limits.credit.maxCorporateIssuerShare)
            }
        }
        state.holdings.forEach { holding ->
            val minimum = when (holding.type) {
                InstrumentType.SHARE, InstrumentType.ETF -> policy.limits.liquidity.sharesMinAvgDailyValueRub
                InstrumentType.BOND -> policy.limits.liquidity.bondsMinAvgDailyValueRub
                InstrumentType.CURRENCY -> null
            }
            val average = holding.profile.averageTradedValue20
            if (minimum != null && minimum.signum() > 0 && (average == null || average < minimum)) {
                result += IlliquidHeld(holding.uid, average, minimum)
            }
            if (!policy.universe.qualifiedInvestor && holding.profile.qualifiedOnly) result += QualifiedOnlyHeld(holding.uid)
        }
        return result
    }

    fun issuerGroups(state: PortfolioState): Map<String, List<Holding>> = state.holdings.filterNot {
        it.type == InstrumentType.ETF || (it.type == InstrumentType.BOND && it.profile.governmentBond)
    }.groupBy { it.profile.issuerGroup.value }

    /** Sum each tag's held value divided by total portfolio value, largest exposure first. */
    fun factorExposure(state: PortfolioState): Map<FactorTag, Ratio> {
        val total = state.totalRub
        if (total.signum() <= 0) return emptyMap()
        return state.holdings.flatMap { it.profile.tags }.toSet().mapNotNull { tag ->
            val value = state.holdings.filter { tag in it.profile.tags }.sumOf { it.valueRub }
            tag to Ratio(value.divide(total, Ratio.SCALE, java.math.RoundingMode.HALF_EVEN))
        }.sortedByDescending { it.second }.toMap(LinkedHashMap())
    }
}
