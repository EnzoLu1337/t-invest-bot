package ru.enzolu.invest.digest.review

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ProfileField
import ru.enzolu.invest.domain.instrument.ProfileSource
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.AveragingDown
import ru.enzolu.invest.domain.policy.BondFeature
import ru.enzolu.invest.domain.policy.Contributions
import ru.enzolu.invest.domain.policy.CreditLimits
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.policy.LimitLevels
import ru.enzolu.invest.domain.policy.Limits
import ru.enzolu.invest.domain.policy.PreCatalystBuy
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.RiskProfile
import ru.enzolu.invest.domain.policy.Rebalancing
import ru.enzolu.invest.domain.policy.RebalancingMethod
import ru.enzolu.invest.domain.policy.RebalancingTrigger
import ru.enzolu.invest.domain.policy.StagedBuying
import ru.enzolu.invest.domain.policy.Strategic
import ru.enzolu.invest.domain.policy.Tactical
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.policy.Universe
import ru.enzolu.invest.domain.policy.Confidence
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.analytics.policy.TradeEvidence
import ru.enzolu.invest.digest.decision.CandidateBuyContext
import ru.enzolu.invest.domain.port.CandidateBuyBinding
import ru.enzolu.invest.domain.port.CandidatePromotionEvidence
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ReviewEvidenceSource
import ru.enzolu.invest.domain.review.ReviewRequest

class ReviewCandidateBuilderTest {
    private val date = LocalDate.parse("2026-12-23")
    private val now = Instant.parse("2026-12-23T16:00:00Z")

    @Test
    fun `builds held candidates with account and instrument scoped evidence`() {
        val fact = fact("F1", "A1", "I1")
        val price = Fact("F2", FactMetric.CLOSE_TO,
            FactValue.Decimal(BigDecimal("123.45"), FactUnit.RUB_PER_UNIT, CurrencyCode.RUB),
            FactSource.MOEX_ISS, date, accountRef = "A1", instrumentRef = "I1")
        val sheet = FactSheet(
            date, now,
            listOf(DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1", "F2"),
                listOf(DigestHolding("I1", "Held", listOf("F1", "F2"))), emptySet())),
            listOf(DigestInstrument("I1", "SBER", "Sberbank")), listOf(fact, price), emptySet(), emptyList(),
            PolicyStatus.DRAFT, true,
        )
        val result = ReviewCandidateBuilder().build(ReviewRequest(now), DigestInput(sheet, null, emptyMap()))
        result.single().code shouldBe "SBER"
        result.single().held shouldBe true
        result.single().evidence.map { it.id } shouldContainExactly listOf("F1", "F2")
        result.single().evidence.single { it.id == "F1" }.accountRef shouldBe "A1"
        result.single().coverage shouldBe ReviewCoverage.VERIFIED
        result.single().attributes["checkPrice"] shouldBe "123.45"
    }

    @Test
    fun `does not leak another account and marks withheld evidence unavailable`() {
        val first = fact("F1", "A1", "I1")
        val second = fact("F2", "A2", "I2")
        val sheet = FactSheet(
            date, now,
            listOf(
                DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"),
                    listOf(DigestHolding("I1", "One", listOf("F1"))), emptySet()),
                DigestAccount("A2", BrokerAccountType.BROKERAGE, date, now, listOf("F2"),
                    listOf(DigestHolding("I2", "Two", listOf("F2"))), emptySet()),
            ),
            listOf(DigestInstrument("I1", "ONE", "One"), DigestInstrument("I2", "Two", "Two")),
            listOf(first, second), emptySet(), emptyList(), PolicyStatus.DRAFT, true,
        )
        val input = DigestInput(sheet, null, emptyMap(),
            research = ru.enzolu.invest.digest.facts.DigestResearch())
        val result = ReviewCandidateBuilder().build(ReviewRequest(now, accountRefs = setOf("A1")), input)
        result.map { it.code } shouldContainExactly listOf("ONE")
    }

    @Test
    fun `preserves bounded screen attributes for the review card`() {
        val fact = fact("F1", "A1", "I2")
        val sheet = FactSheet(
            date, now,
            listOf(DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, emptyList(), emptyList(), emptySet())),
            listOf(DigestInstrument("I2", "ETF", "Fund")), listOf(fact), emptySet(), emptyList(),
            PolicyStatus.DRAFT, true,
        )
        val candidate = ReviewCandidate(
            "I2", "ETF", "A1", false,
            listOf(ReviewEvidence("F1", ReviewEvidenceSource.CANDIDATE_SCREEN, date, "A1", "I2", "CLOSE_TO")),
            ReviewCoverage.PARTIAL,
            attributes = mapOf("assetClass" to "FUND", "fee" to "0.01"),
        )

        val result = ReviewCandidateBuilder().build(ReviewRequest(now), DigestInput(sheet, null, emptyMap()).withReviewCandidates(listOf(candidate)))

        result.single().attributes shouldBe mapOf("assetClass" to "FUND", "fee" to "0.01")
    }

    @Test
    fun `keeps held watched and newly screened candidates per eligible account`() {
        val heldFact = fact("F1", "A1", "I1")
        val watchedFact = fact("F2", "A1", "I2")
        val screenFact = fact("F3", "A1", "I3")
        val secondScreenFact = fact("F4", "A2", "I3")
        val excludedFact = fact("F5", "A1", "I4")
        val sheet = sheet(
            accounts = listOf(
                DigestAccount("A1", BrokerAccountType.BROKERAGE, date, now, listOf("F1"),
                    listOf(DigestHolding("I1", "Held", listOf("F1"))), emptySet()),
                DigestAccount("A2", BrokerAccountType.BROKERAGE, date, now, emptyList(), emptyList(), emptySet()),
            ),
            instruments = listOf("I1" to "HELD", "I2" to "WATCH", "I3" to "NEW", "I4" to "EXCLUDED"),
            facts = listOf(heldFact, watchedFact, screenFact, secondScreenFact, excludedFact),
        )
        val screened = listOf(
            reviewCandidate("I3", "NEW", "A1", screenFact, coverage = ReviewCoverage.PARTIAL),
            reviewCandidate("I3", "NEW", "A2", secondScreenFact, coverage = ReviewCoverage.PARTIAL),
            reviewCandidate("I4", "EXCLUDED", "A1", excludedFact),
        )
        val input = DigestInput(sheet, policy(excluded = setOf("I4")), emptyMap(), accountRefsById = mapOf(1L to "A1"))
            .withCandidateBuyContexts(mapOf("I2" to outsideContext("A1", "I2", "WATCH", watchedFact)))
            .withReviewCandidates(screened)
        input.policy?.universe?.exclude shouldBe setOf("I4")
        ReviewResearch().collect(input).coverage shouldBe ReviewCoverage.UNAVAILABLE

        val result = ReviewCandidateBuilder().build(ReviewRequest(now), input)

        result.map { it.accountRef to it.instrumentRef } shouldContainExactlyInAnyOrder listOf(
            "A1" to "I1", "A1" to "I2", "A1" to "I3", "A2" to "I3",
        )
        val repeated = input.withReviewCandidates(screened + screened)
        val capped = ReviewCandidateBuilder().build(ReviewRequest(now, candidateLimit = 1), repeated)
        capped.count { it.held } shouldBe 1
        capped.count { !it.held } shouldBe 1
        val positions = (1..3).map { index ->
            val ref = "I${index + 10}"
            val f = fact("F${index + 10}", "A1", ref)
            DigestHolding(ref, "Held", listOf(f.id)) to f
        }
        val larger = repeated.copy(sheet = sheet.copy(
            accounts = listOf(sheet.accounts.first().copy(holdings = positions.map { it.first })) + sheet.accounts.last(),
            instruments = sheet.instruments + positions.map { DigestInstrument(it.first.instrumentRef!!, "TEST", "Test") },
            facts = sheet.facts + positions.map { it.second }))
        val limited = ReviewCandidateBuilder().build(ReviewRequest(now, candidateLimit = 1), larger)
        limited.count { it.held } shouldBe 3
        limited.count { !it.held } shouldBe 1
        ReviewCandidateBuilder().build(ReviewRequest(now, candidateLimit = 0), repeated).single().held shouldBe true
        result.first { it.instrumentRef == "I1" }.held shouldBe true
        result.first { it.instrumentRef == "I2" }.held shouldBe false
        result.filter { it.instrumentRef == "I3" }.size shouldBe 2
        result.first { it.instrumentRef == "I2" }.coverage shouldBe ReviewCoverage.PARTIAL
    }

    private fun fact(id: String, account: String, instrument: String) = Fact(
        id, FactMetric.MARKET_VALUE,
        FactValue.Decimal(BigDecimal("100"), FactUnit.MONEY, ru.enzolu.invest.domain.money.CurrencyCode.RUB),
        FactSource.TINVEST, date, accountRef = account, instrumentRef = instrument,
    )

    private fun reviewCandidate(ref: String, code: String, account: String, fact: Fact,
        coverage: ReviewCoverage = ReviewCoverage.VERIFIED) = ReviewCandidate(
        ref, code, account, false,
        listOf(ReviewEvidence(fact.id, ReviewEvidenceSource.CANDIDATE_SCREEN, fact.date, account, ref, fact.metric.name,
            coverage = coverage)), coverage,
    )

    private fun outsideContext(account: String, ref: String, code: String, fact: Fact) = CandidateBuyContext(
        CandidateBuyBinding(InstrumentUid(ref), 1, account, code, setOf(fact.id), ref),
        CandidatePromotionEvidence(true, true, true, true, true, false),
        Instrument(InstrumentUid(ref), "FIGI-$ref", code, "TQBR", null,
            ru.enzolu.invest.domain.instrument.InstrumentType.SHARE, code, null, 1, CurrencyCode.RUB, null,
            emptySet(), "ISSUER-$ref", now),
        InstrumentProfile(InstrumentUid(ref), ProfileField("ISSUER-$ref", ProfileSource.CALC, now), true,
            null, emptySet(), null, false, false, false, null, null, BigDecimal("100000")),
        BigDecimal("100"), null, mapOf(fact.id to TradeEvidence(fact.date)), listOf(fact),
    )

    private fun sheet(accounts: List<DigestAccount>, instruments: List<Pair<String, String>>, facts: List<Fact>) =
        FactSheet(date, now, accounts, instruments.map { DigestInstrument(it.first, it.second, it.second) }, facts,
            emptySet(), emptyList(), PolicyStatus.DRAFT, true)

    private fun policy(excluded: Set<String>) = InvestmentPolicy(
        PolicyStatus.DRAFT,
        Strategic(5, RiskProfile.MODERATE, Contributions(BigDecimal("1000"), 1), emptyMap(), Ratio(BigDecimal(".15")),
            Rebalancing(RebalancingMethod.CONTRIBUTIONS_FIRST, RebalancingTrigger.BAND_BREACH)),
        Limits(
            LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))),
            LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))),
            LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))), emptyMap(),
            LimitLevels(Ratio(BigDecimal(".08")), Ratio(BigDecimal(".12"))), Ratio(BigDecimal(".05")),
            ru.enzolu.invest.domain.policy.LiquidityLimits(BigDecimal.ZERO, BigDecimal.ZERO),
            CreditLimits(requireNotNull(ru.enzolu.invest.domain.policy.CreditRating.parse("AAA")), emptySet(), Ratio(BigDecimal.ONE), Ratio(BigDecimal.ONE)),
            Ratio.ZERO,
        ),
        Tactical(emptyMap(), StagedBuying(1, 1), Ratio(BigDecimal(".10")), PreCatalystBuy(false, Confidence.HIGH),
            AveragingDown(false, Ratio.ZERO, 0, 0), emptySet()),
        Universe(false, "all", emptySet(), false, setOf(CurrencyCode.RUB), 8, 8, 0, excluded),
        emptyList(),
    )
}
