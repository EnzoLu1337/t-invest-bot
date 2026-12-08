package ru.enzolu.invest.analytics.policy

import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ProfileField
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.instrument.RatingInfo
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.*

class PolicyCheckTest {
    private fun r(value: String) = Ratio(BigDecimal(value))
    private val uid = InstrumentUid("bank-uid")
    private val bank = InstrumentProfile(
        uid, ProfileField("bank-group", ProfileSource.MOEX_ISS, Instant.EPOCH), true, "financial",
        setOf(FactorTag.BANKS, FactorTag.RATE_SENSITIVE), null, true, false, false, null, null, BigDecimal("20000000"),
    )
    private fun policy() = InvestmentPolicy(
        PolicyStatus.DRAFT,
        Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
            AssetClass.entries.associateWith { Band(r("0.25"), r("0.25")) }, r("0.15"),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        Limits(
            LimitLevels(r("0.20"), r("0.30")), LimitLevels(r("0.30"), r("0.40")),
            LimitLevels(r("0.30"), r("0.40")), mapOf(FactorTag.BANKS to LimitLevels(r("0.20"), r("0.30"))),
            LimitLevels(r("0.10"), r("0.20")), r("0.05"),
            LiquidityLimits(BigDecimal("10000000"), BigDecimal("1000000")),
            CreditLimits(CreditRating.parse("A-")!!, setOf(BondFeature.STRUCTURED), r("0.30"), r("0.05")), r("0.0004"),
        ),
        Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM), StagedBuying(3, 5),
            r("0.05"), PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, r("0.10"), 30, 2),
            setOf(ThesisReviewEvent.REPORT)),
        Universe(false, "MOEXBMI", setOf("ofz", "corporate"), true, emptySet(), 5, 2, 60, emptySet()),
        emptyList(),
    )
    private fun state(value: String = "250", cash: String = "750") = PortfolioState(
        listOf(Holding(uid, InstrumentType.SHARE, BigDecimal.ONE, BigDecimal(value), bank)), BigDecimal(cash),
    )

    @Test
    fun `allocation includes cash and reports each class outside its target band`() {
        val deviations = PolicyCheck.check(policy(), state(), null)

        deviations.filterIsInstance<AllocationBreach>().map { it.assetClass to it.actual }.toSet() shouldBe
            setOf(AssetClass.CASH to r("0.75"))
    }

    @Test
    fun `checks soft and hard position issuer sector and configured factor limits`() {
        val over = state(value = "350", cash = "650")
        val breaches = PolicyCheck.check(policy(), over, null).filterIsInstance<LimitBreach>()

        breaches.map { it.limit.key to it.level }.toSet() shouldContainAll setOf(
            LimitKey.POSITION_SHARE to BreachLevel.HARD,
            LimitKey.ISSUER_SHARE to BreachLevel.SOFT,
            LimitKey.SECTOR_SHARE to BreachLevel.SOFT,
            LimitKey.FACTOR_SHARE to BreachLevel.HARD,
        )
        breaches.first { it.limit.key == LimitKey.POSITION_SHARE }.actual shouldBe r("0.35")
    }

    @Test
    fun `credit liquidity qualification and drawdown rules produce typed deviations`() {
        val bondUid = InstrumentUid("corp")
        val bond = bank.copy(uid = bondUid, issuerGroup = bank.issuerGroup.copy(value = "corp"), sector = "industrial",
            tags = emptySet(), bondFeatures = ProfileField(setOf(BondFeature.STRUCTURED), ProfileSource.MOEX_ISS, Instant.EPOCH),
            bondFeaturesKnown = true, qualifiedOnly = true, rating = null, averageTradedValue20 = null)
        val illiquidBank = bank.copy(averageTradedValue20 = BigDecimal("5000000"))
        val portfolio = PortfolioState(listOf(
            Holding(uid, InstrumentType.SHARE, BigDecimal.ONE, BigDecimal("100"), illiquidBank),
            Holding(bondUid, InstrumentType.BOND, BigDecimal.ONE, BigDecimal("400"), bond),
        ), BigDecimal("500"))

        val deviations = PolicyCheck.check(policy(), portfolio, r("-0.20"))

        deviations shouldContainAll listOf(
            ForbiddenFeatureHeld(bondUid, BondFeature.STRUCTURED), RatingUnknownHeld(bondUid),
            IlliquidHeld(uid, BigDecimal("5000000"), BigDecimal("10000000")),
            IlliquidHeld(bondUid, null, BigDecimal("1000000")), QualifiedOnlyHeld(bondUid),
            DrawdownAlert(r("-0.20"), r("0.15")),
        )
        PolicyCheck.factorExposure(portfolio)[FactorTag.BANKS] shouldBe r("0.10")
    }

    @Test
    fun `disabled liquidity floor does not flag a missing average`() {
        val base = policy()
        val disabled = base.copy(limits = base.limits.copy(liquidity = LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO)))
        val original = state()
        val holding = original.holdings.single()
        val portfolio = original.copy(holdings = listOf(holding.copy(profile = bank.copy(averageTradedValue20 = null))))

        PolicyCheck.check(disabled, portfolio, null).filterIsInstance<IlliquidHeld>() shouldBe emptyList()
    }
}
