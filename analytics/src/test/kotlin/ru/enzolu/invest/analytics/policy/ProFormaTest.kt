package ru.enzolu.invest.analytics.policy

import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.comparables.shouldBeEqualComparingTo
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.*
import ru.enzolu.invest.domain.policy.*

class ProFormaTest {
    private fun r(value: String) = Ratio(BigDecimal(value))
    private val now = Instant.EPOCH
    private fun profile(uid: InstrumentUid, sector: String? = "financial", tags: Set<FactorTag> = emptySet(),
                        issuer: String = uid.value, bond: Boolean = false, known: Boolean = true,
                        features: Set<BondFeature> = emptySet(), rating: String? = "AAA",
                        liquid: BigDecimal? = BigDecimal("20000000"), qualified: Boolean = false) = InstrumentProfile(
        uid, ProfileField(issuer, ProfileSource.MOEX_ISS, now), true, sector, tags,
        if (bond) ProfileField(features, ProfileSource.MOEX_ISS, now) else null,
        known, false, qualified,
        rating?.let { ProfileField(RatingInfo(CreditRating.parse(it)!!, "agency", java.time.LocalDate.parse("2026-01-01")), ProfileSource.OVERRIDE, now) },
        null, liquid,
    )
    private fun policy(position: LimitLevels = LimitLevels(r("0.20"), r("0.40")),
                       issuer: LimitLevels = LimitLevels(r("1"), r("1")),
                       sector: LimitLevels = LimitLevels(r("1"), r("1")),
                       factor: LimitLevels = LimitLevels(r("1"), r("1")),
                       tranche: LimitLevels = LimitLevels(r("1"), r("1")), minCash: Ratio = Ratio.ZERO,
                       forbidden: Set<BondFeature> = emptySet(), minRating: String = "BBB",
                       shareLiquidity: String = "10000000", bondLiquidity: String = "1000000",
                       qualifiedInvestor: Boolean = false, commission: String = "0") = InvestmentPolicy(
        PolicyStatus.DRAFT,
        Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("10000"), 10),
            AssetClass.entries.associateWith { Band(r("0.25"), r("0.25")) }, r("0.15"),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        Limits(position, issuer, sector, mapOf(FactorTag.BANKS to factor), tranche, minCash,
            LiquidityLimits(BigDecimal(shareLiquidity), BigDecimal(bondLiquidity)),
            CreditLimits(CreditRating.parse(minRating)!!, forbidden, r("1"), r("1")), r(commission)),
        Tactical(mapOf(TradeSide.BUY to Confidence.MEDIUM, TradeSide.SELL to Confidence.MEDIUM), StagedBuying(3, 5),
            r("0.05"), PreCatalystBuy(true, Confidence.HIGH), AveragingDown(true, r("0.10"), 30, 2),
            setOf(ThesisReviewEvent.REPORT)),
        Universe(qualifiedInvestor, "MOEXBMI", setOf("ofz", "corporate"), true, emptySet(), 5, 2, 60, emptySet()), emptyList(),
    )
    private fun state(cash: String = "1000", holdings: List<Holding> = emptyList()) = PortfolioState(holdings, BigDecimal(cash))
    private fun holding(uid: InstrumentUid, pieces: String, value: String, p: InstrumentProfile) =
        Holding(uid, InstrumentType.SHARE, BigDecimal(pieces), BigDecimal(value), p)
    private fun trade(uid: InstrumentUid, lots: Int, priority: Int = 1, side: TradeSide = TradeSide.BUY,
                      lotSize: Int = 1, price: String = "100", overrides: Set<LimitRef> = emptySet()) =
        ProposedTrade(uid, side, lots, lotSize, BigDecimal(price), priority, overrides)
    private fun run(policy: InvestmentPolicy, start: PortfolioState, profiles: Map<InstrumentUid, InstrumentProfile>,
                    vararg trades: ProposedTrade, trancheOverride: Boolean = false) =
        ProForma.run(policy, start, profiles, trades.toList(), trancheOverride)

    private val today = java.time.LocalDate.of(2026, 12, 8)
    private fun context(uid: InstrumentUid) = TradeContext(
        profile(uid), today, lastPurchase = null, beforeCatalyst = false,
        lossFromAverage = Ratio.ZERO, averagingCount = 0, thesisConfirmed = null,
        evidence = mapOf("cost" to TradeEvidence(today, valuation = true), "risk" to TradeEvidence(today)),
    )
    private fun proposal(uid: InstrumentUid) = TradeProposal(
        trade(uid, 2), BigDecimal("201"), Confidence.MEDIUM, today.plusDays(1),
        supporting = setOf("cost"), opposing = setOf("risk"), valuation = setOf("cost"),
    )

    @Test
    fun `plan excludes overbudget or stale trades before joint sizing and charges commissions once`() {
        val a = InstrumentUid("a")
        val b = InstrumentUid("b")
        val c = InstrumentUid("c")
        val policy = policy(commission = "0.001", position = LimitLevels(r("0.5"), r("0.6")),
            tranche = LimitLevels(r("0.3"), r("0.5")))
        val result = TradePlan.validate(today, policy, state(),
            mapOf(a to context(a), b to context(b).copy(priceDate = today.minusDays(1)), c to context(c)),
            listOf(proposal(a).copy(maxBudgetRub = BigDecimal("200.19")), proposal(b), proposal(c)))
        result.decisions.map { it.blocks } shouldBe listOf(setOf(TradeBlock.BUDGET), setOf(TradeBlock.PRICE), emptySet())
        result.plan.outcomes.single().lots shouldBe 2
        result.plan.after.cashRub shouldBeEqualComparingTo BigDecimal("799.8")
        result.decisions.last().outcome shouldBe result.plan.outcomes.single()
    }

    @Test
    fun `a buy requires local valuation and opposing evidence and cannot waive tactical rules`() {
        val uid = InstrumentUid("a")
        val p = proposal(uid).copy(confidence = Confidence.LOW, opposing = emptySet(), valuation = setOf("risk"))
        val local = context(uid).copy(lastPurchase = today.minusDays(4), beforeCatalyst = true,
            lossFromAverage = r("0.11"), averagingCount = 2)
        val result = TradePlan.validate(today, policy(), state(), mapOf(uid to local), listOf(p))
        result.decisions.single().blocks shouldBe setOf(TradeBlock.CONFIDENCE, TradeBlock.COUNTERARGUMENT,
            TradeBlock.VALUATION, TradeBlock.BUY_INTERVAL, TradeBlock.CATALYST, TradeBlock.AVERAGING)
        result.plan.outcomes shouldBe emptyList()
    }

    @Test
    fun `untrusted overrides and unsupported evidence never waive limits`() {
        val uid = InstrumentUid("a")
        val limit = LimitRef(LimitKey.POSITION_SHARE)
        val p = proposal(uid).copy(trade = trade(uid, 3, overrides = setOf(limit)), maxBudgetRub = BigDecimal("300"))
        fun review(proposal: TradeProposal, local: TradeContext = context(uid)) =
            TradePlan.validate(today, policy(), state(), mapOf(uid to local), listOf(proposal)).decisions.single()
        review(p).outcome!!.lots shouldBe 2
        val justified = p.copy(confidence = Confidence.HIGH,
            overrides = mapOf(limit to OverrideReason("cost", "Ограниченный объём", "Диверсификация")))
        review(justified).outcome!!.lots shouldBe 3
        review(justified.copy(supporting = setOf("unknown"))).blocks shouldContain TradeBlock.EVIDENCE
        review(justified, context(uid).copy(evidence = mapOf("cost" to TradeEvidence(today.plusDays(1), true),
            "risk" to TradeEvidence(today)))).blocks shouldContain TradeBlock.EVIDENCE
    }

    @Test
    fun `a blocked duplicate cannot cancel a valid independent recommendation`() {
        val a = InstrumentUid("a")
        val b = InstrumentUid("b")
        val result = TradePlan.validate(today, policy(), state(), mapOf(a to context(a), b to context(b)),
            listOf(proposal(a), proposal(a), proposal(b)))
        result.decisions.take(2).all { TradeBlock.DUPLICATE in it.blocks } shouldBe true
        result.plan.outcomes.single().trade.uid shouldBe b
    }

    @Test
    @org.junit.jupiter.api.Timeout(value = 5, threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
    fun `large joint plan trims concentration and cash without scanning every lot`() {
        val a = InstrumentUid("first")
        val b = InstrumentUid("second")
        val profiles = mapOf(a to profile(a), b to profile(b))
        val trades = listOf(trade(b, 600000, priority = 2, price = "0.001"),
            trade(a, 600000, priority = 1, price = "0.001"))
        val result = ProForma.run(policy(tranche = LimitLevels(r("0.25"), r("0.5"))), state(), profiles, trades)
        result.outcomes.map { it.lots } shouldBe listOf(50000, 200000)
        result.outcomes.map { it.status } shouldBe listOf(TradeStatus.REDUCED, TradeStatus.REDUCED)
        result.after.cashRub shouldBeEqualComparingTo BigDecimal("750")
        result.cashShareAfter shouldBe r("0.75")
        result.trancheShare shouldBe r("0.25")
    }

    @Test
    fun `reject mutually exclusive proposals before undoing a purchase that funds a sale of the same UID`() {
        val uid = InstrumentUid("same")
        io.kotest.assertions.throwables.shouldThrow<IllegalArgumentException> {
            run(policy(minCash = r("0.99")), state(), mapOf(uid to profile(uid)),
                trade(uid, 2), trade(uid, 1, side = TradeSide.SELL))
        }
    }

    @Test
    fun `full request breaks two limits but only position blocks the next lot`() {
        val uid = InstrumentUid("share")
        val p = profile(uid, tags = setOf(FactorTag.BANKS))
        val pol = policy(factor = LimitLevels(r("0.35"), r("0.60")))
        val check = ProForma.inspect(pol, state(), p, trade(uid, 5))
        check.maximum.outcomes.single().lots shouldBe 2
        check.result.outcomes.single().lots shouldBe 2
        check.requested.filter { it.breached }.map { it.key } shouldBe listOf(LimitKey.POSITION_SHARE, LimitKey.FACTOR_SHARE)
        check.next.filter { it.breached }.map { it.key } shouldBe listOf(LimitKey.POSITION_SHARE)
        check.requested.single { it.key == LimitKey.FACTOR_SHARE }.actual shouldBe r("0.5")
        check.next.single { it.key == LimitKey.FACTOR_SHARE }.actual shouldBe r("0.3")
        val small = ProForma.inspect(pol, state(), p, trade(uid, 1))
        small.result.outcomes.single().lots shouldBe 1
        small.maximum.outcomes.single().lots shouldBe 2
        small.maximum.outcomes.single().status shouldBe TradeStatus.ACCEPTED
    }

    @Test
    @org.junit.jupiter.api.Timeout(value = 10, threadMode = org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD)
    fun `tiny prices do not require a linear scan or overflow when finding maximum`() {
        val uid = InstrumentUid("tiny")
        val pol = policy(tranche = LimitLevels(r("0.1"), r("0.4")))
        val check = ProForma.inspect(pol, state(), profile(uid), trade(uid, Int.MAX_VALUE, price = "0.000001"))
        check.maximum.outcomes.single().lots shouldBe 100_000_000
        check.next.filter { it.breached }.map { it.key } shouldBe listOf(LimitKey.TRANCHE_SHARE_OF_CASH)
        check.requested.single { it.key == LimitKey.TRANCHE_SHARE_OF_CASH }.actual shouldBe r("2.147483647")
        val capped = ProForma.inspect(pol, state(), profile(uid), trade(uid, 1, price = "0.000000001"))
        capped.maximum.outcomes.single().lots shouldBe Int.MAX_VALUE
        capped.next shouldBe emptyList()
    }

    @Test
    fun `single trade maxima respect hard gates and held whole lots`() {
        val uid = InstrumentUid("held")
        val p = profile(uid, liquid = null)
        val start = state("1000", listOf(holding(uid, "25", "2500", p)))
        val blocked = ProForma.inspect(policy(), start, p, trade(uid, 1))
        blocked.maximum.outcomes.single().lots shouldBe 0
        blocked.next shouldBe emptyList()
        val sale = ProForma.inspect(policy(), start, p, trade(uid, 1, side = TradeSide.SELL, lotSize = 10))
        sale.maximum.outcomes.single().lots shouldBe 2
        sale.maximum.after.holdings.single().pieces shouldBeEqualComparingTo BigDecimal("5")
        sale.requested shouldBe emptyList()
    }

    @Test
    fun `maximum matches whole lot plan across cash fee and concentration boundaries`() {
        val uid = InstrumentUid("new")
        val parent = InstrumentUid("held")
        val old = profile(parent, issuer = "group", tags = setOf(FactorTag.BANKS))
        val p = profile(uid, issuer = "group", tags = setOf(FactorTag.BANKS))
        val start = state("800", listOf(holding(parent, "2", "200", old)))
        val open = LimitLevels(r("1"), r("1"))
        val cap = LimitLevels(r("0.40"), r("0.50"))
        val policies = listOf(
            policy(position = open), policy(position = open, commission = "0.01"),
            policy(position = open, issuer = cap), policy(position = open, sector = cap),
            policy(position = open, factor = cap), policy(position = open, tranche = cap),
            policy(position = open, minCash = r("0.60")), policy(position = open, minCash = r("0.60"), commission = "0.01"),
            policy(position = cap, issuer = cap, factor = cap, sector = cap, commission = "0.01"),
        )
        val expected = listOf(8, 7, 2, 2, 2, 3, 2, 1, 1)
        policies.zip(expected).forEach { (pol, maximum) ->
            for (lots in listOf(1, 2, 3, 8, 10)) {
                val request = trade(uid, lots, lotSize = 4, price = "25")
                val check = ProForma.inspect(pol, start, p, request)
                check.maximum.outcomes.single().lots shouldBe maximum
                val plan = run(pol, start, mapOf(uid to p), request)
                check.result.outcomes.single().lots shouldBe plan.outcomes.single().lots
                check.result.after shouldBe plan.after
                check.result.trancheShare shouldBe plan.trancheShare
            }
        }
    }

    @Test
    fun `corporate floater cap uses bond denominator and fixed bond can dilute a prior breach`() {
        val uid = InstrumentUid("corp")
        val prior = InstrumentUid("prior")
        val plain = profile(prior, bond = true)
        val floater = profile(uid, bond = true, features = setOf(BondFeature.FLOATING))
        val base = policy(position = LimitLevels(r("1"), r("1")))
        val pol = base.copy(limits = base.limits.copy(credit = base.limits.credit.copy(
            maxFloaterShareOfBonds = r("0.5"), maxCorporateIssuerShare = r("0.4"))))
        val start = state("800", listOf(Holding(prior, InstrumentType.BOND, BigDecimal("2"), BigDecimal("200"), plain)))
        val check = ProForma.inspect(pol, start, floater, trade(uid, 6))
        check.maximum.outcomes.single().lots shouldBe 2
        check.next.filter { it.breached }.map { it.rule } shouldBe listOf(HardRule.FLOATER_SHARE)
        val fixed = ProForma.inspect(pol, check.maximum.after, plain, trade(prior, 10))
        fixed.maximum.outcomes.single().lots shouldBe 2
        fixed.next.filter { it.breached }.map { it.rule } shouldBe listOf(HardRule.CORPORATE_ISSUER_SHARE)
    }

    @Test
    fun `existing unrelated exposure retains its own subject when blocking another buy`() {
        val uid = InstrumentUid("new")
        val prior = InstrumentUid("prior")
        val start = state("700", listOf(holding(prior, "3", "300", profile(prior))))
        val check = ProForma.inspect(policy(), start, profile(uid), trade(uid, 1))
        check.maximum.outcomes.single().lots shouldBe 0
        check.next.single { it.breached }.subject shouldBe prior.value
    }

    @Test
    fun `buy without override reduces to soft position limit`() {
        val uid = InstrumentUid("sber"); val p = profile(uid)
        val result = run(policy(), state(), mapOf(uid to p), trade(uid, 5)).outcomes.single()
        result.status shouldBe TradeStatus.REDUCED
        result.lots shouldBe 2 // 2×100 / 1,000 = 20%; third lot exceeds soft 20%.
        result.notes shouldContain ReducedToLimit(LimitRef(LimitKey.POSITION_SHARE), BreachLevel.SOFT)
    }

    @Test
    fun `soft override accepts soft breach and above hard reduces to hard`() {
        val uid = InstrumentUid("sber"); val p = profile(uid); val ref = LimitRef(LimitKey.POSITION_SHARE)
        val softBreach = run(policy(), state(), mapOf(uid to p), trade(uid, 3, overrides = setOf(ref))).outcomes.single()
        softBreach.status shouldBe TradeStatus.ACCEPTED
        softBreach.lots shouldBe 3 // Portfolio total stays 1,000 with zero commission; holding is 300 / 1,000 = 30%.
        softBreach.notes shouldContain OverrideUsed(ref)

        val aboveHard = run(policy(), state(), mapOf(uid to p), trade(uid, 6, overrides = setOf(ref))).outcomes.single()
        aboveHard.status shouldBe TradeStatus.REDUCED
        aboveHard.lots shouldBe 4 // A buy of 400 / 1,000 = 40% is at hard; 500 / 1,000 exceeds hard.
        aboveHard.notes shouldContain ReducedToLimit(ref, BreachLevel.HARD)
    }

    @Test
    fun `all hard buy gates block with their typed reason`() {
        val uid = InstrumentUid("corp")
        fun blocked(p: InstrumentProfile, pol: InvestmentPolicy = policy()) =
            run(pol, state(), mapOf(uid to p), trade(uid, 1)).outcomes.single().notes
        blocked(profile(uid, bond = true, features = setOf(BondFeature.STRUCTURED)),
            policy(forbidden = setOf(BondFeature.STRUCTURED))) shouldContain HardRuleBlock(HardRule.FORBIDDEN_FEATURE)
        blocked(profile(uid, bond = true, known = false, rating = null)) shouldContain HardRuleBlock(HardRule.FEATURES_UNKNOWN)
        blocked(profile(uid, bond = true, rating = null)) shouldContain HardRuleBlock(HardRule.RATING_UNKNOWN)
        blocked(profile(uid, bond = true, rating = "BB")) shouldContain HardRuleBlock(HardRule.RATING_BELOW_MINIMUM)
        blocked(profile(uid, liquid = null)) shouldContain HardRuleBlock(HardRule.ILLIQUID)
        blocked(profile(uid, qualified = true)) shouldContain HardRuleBlock(HardRule.QUALIFIED_ONLY)
        val noCash = run(policy(), state("99"), mapOf(uid to profile(uid)), trade(uid, 1, price = "100")).outcomes.single()
        noCash.status shouldBe TradeStatus.BLOCKED
        noCash.notes shouldContain HardRuleBlock(HardRule.NOT_ENOUGH_CASH)
    }

    @Test
    fun `available cash caps buy lots and min cash after plan trims lowest priority buy`() {
        val a = InstrumentUid("a"); val b = InstrumentUid("b"); val profiles = mapOf(a to profile(a), b to profile(b))
        val uncappedPosition = LimitLevels(r("1"), r("1"))
        val cashCapped = run(policy(position = uncappedPosition), state(), profiles, trade(a, 15)).outcomes.single()
        cashCapped.status shouldBe TradeStatus.REDUCED
        cashCapped.lots shouldBe 10
        val minimumCash = run(policy(position = uncappedPosition, minCash = r("0.50")), state(), profiles, trade(a, 8)).outcomes.single()
        minimumCash.status shouldBe TradeStatus.REDUCED
        minimumCash.lots shouldBe 5
        minimumCash.notes shouldContain HardRuleBlock(HardRule.MIN_CASH_AFTER_PLAN)
        minimumCash.amountRub shouldBeEqualComparingTo BigDecimal("500")
    }

    @Test
    fun `tranche limit trims lower priority buy and override uses hard tranche cap`() {
        val a = InstrumentUid("a"); val b = InstrumentUid("b"); val profiles = mapOf(a to profile(a), b to profile(b))
        val limited = run(policy(position = LimitLevels(r("1"), r("1")),
            tranche = LimitLevels(r("0.20"), r("0.40"))), state(), profiles,
            trade(a, 1, priority = 1), trade(b, 2, priority = 2))
        limited.outcomes[0].lots shouldBe 1
        limited.outcomes[1].lots shouldBe 1
        limited.outcomes[1].status shouldBe TradeStatus.REDUCED // total buys = 200 / initial cash 1,000 = 20%.
        val overridden = run(policy(position = LimitLevels(r("1"), r("1")),
            tranche = LimitLevels(r("0.20"), r("0.40"))), state(), profiles,
            trade(a, 5), trancheOverride = true)
        overridden.outcomes.single().lots shouldBe 4
        overridden.trancheShare shouldBe r("0.40")
    }

    @Test
    fun `sell caps at held whole lots and blocks when no complete lot is held`() {
        val uid = InstrumentUid("held"); val p = profile(uid)
        val start = state("0", listOf(holding(uid, "25", "2500", p)))
        val sellPolicy = policy(position = LimitLevels(r("0.20"), r("0.40")), issuer = LimitLevels(r("0.20"), r("0.40")),
            sector = LimitLevels(r("0.20"), r("0.40")), factor = LimitLevels(r("0.20"), r("0.40")))
        val sold = run(sellPolicy, start, mapOf(uid to p), trade(uid, 5, side = TradeSide.SELL, lotSize = 10)).outcomes.single()
        sold.status shouldBe TradeStatus.REDUCED
        sold.lots shouldBe 2
        sold.amountRub shouldBeEqualComparingTo BigDecimal("2000")
        val fractional = state("0", listOf(holding(uid, "5", "500", p)))
        val blocked = run(sellPolicy, fractional, mapOf(uid to p), trade(uid, 1, side = TradeSide.SELL, lotSize = 10)).outcomes.single()
        blocked.status shouldBe TradeStatus.BLOCKED
        blocked.notes shouldContain HardRuleBlock(HardRule.NOTHING_TO_SELL)
    }

    @Test
    fun `partial sale at a different price retains the unsold position at its snapshot valuation`() {
        val uid = InstrumentUid("held")
        val p = profile(uid)
        val start = state("0", listOf(holding(uid, "10", "1000", p)))
        val result = run(policy(), start, mapOf(uid to p), trade(uid, 5, side = TradeSide.SELL, price = "250"))

        val remaining = result.after.holdings.single()
        remaining.pieces shouldBeEqualComparingTo BigDecimal("5")
        remaining.valueRub shouldBeEqualComparingTo BigDecimal("500")
        result.after.cashRub shouldBeEqualComparingTo BigDecimal("1250")
        result.after.totalRub shouldBeEqualComparingTo BigDecimal("1750")
    }

    @Test
    fun `bond credit caps cannot be overridden`() {
        val uid = InstrumentUid("corp")
        val floater = profile(uid, bond = true, features = setOf(BondFeature.FLOATING))
        val plain = profile(uid, bond = true)
        val base = policy(position = LimitLevels(r("1"), r("1")))
        val policy = base.copy(limits = base.limits.copy(credit = base.limits.credit.copy(
            maxFloaterShareOfBonds = r("0.30"), maxCorporateIssuerShare = r("0.05"),
        )))
        val buy = trade(uid, 1, overrides = setOf(LimitRef(LimitKey.ISSUER_SHARE)))

        run(policy, state(), mapOf(uid to floater), buy).outcomes.single().notes shouldContain
            HardRuleBlock(HardRule.FLOATER_SHARE)
        val blocked = run(policy, state(), mapOf(uid to plain), buy).outcomes.single()
        blocked.status shouldBe TradeStatus.BLOCKED
        blocked.notes shouldContain HardRuleBlock(HardRule.CORPORATE_ISSUER_SHARE)
    }

    @Test
    fun `priority processes earlier trade before lower priority concentration reduction`() {
        val first = InstrumentUid("first"); val second = InstrumentUid("second")
        val p1 = profile(first, sector = "financial", tags = setOf(FactorTag.BANKS))
        val p2 = profile(second, sector = "financial", tags = setOf(FactorTag.BANKS))
        val start = state("1000", listOf(holding(first, "0", "0", p1)))
        val result = run(policy(position = LimitLevels(r("1"), r("1")), sector = LimitLevels(r("1"), r("1")),
            factor = LimitLevels(r("0.20"), r("0.30"))), start, mapOf(first to p1, second to p2),
            trade(first, 1, priority = 1), trade(second, 2, priority = 2))
        result.outcomes[0].lots shouldBe 1
        result.outcomes[1].lots shouldBe 1 // First position is 10% of total; second trade reduces to aggregate bank soft cap 20%.
        result.outcomes[1].status shouldBe TradeStatus.REDUCED
    }
}
