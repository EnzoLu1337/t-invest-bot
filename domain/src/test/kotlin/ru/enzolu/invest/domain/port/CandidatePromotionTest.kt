package ru.enzolu.invest.domain.port

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid

class CandidatePromotionTest {
    private val complete = CandidatePromotionEvidence(
        researched = true, valuationVerified = true, supportVerified = true,
        profileComplete = true, proFormaAccepted = true, held = false,
    )

    @Test
    fun `buy requires every independent guard`() {
        CandidatePromotion.decide(CandidatePromotionAction.BUY, complete) shouldBe CandidatePromotionResult.Buy
        listOf(
            complete.copy(researched = false) to "research-required",
            complete.copy(valuationVerified = false) to "valuation-required",
            complete.copy(supportVerified = false) to "verified-support-required",
            complete.copy(profileComplete = false) to "complete-profile-required",
            complete.copy(proFormaAccepted = false) to "pro-forma-blocked",
            complete.copy(held = true) to "held-instrument",
        ).forEach { (evidence, reason) ->
            CandidatePromotion.decide(CandidatePromotionAction.BUY, evidence) shouldBe CandidatePromotionResult.Rejected(reason)
        }
    }

    @Test
    fun `accepted buy keeps exact candidate binding and evidence ids`() {
        val binding = CandidateBuyBinding(
            uid = InstrumentUid("uid-share"), accountId = 42L, accountRef = "main",
            code = "SBER", evidenceIds = setOf("F1", "F2"), instrumentRef = "I-CANDIDATE",
        )

        CandidatePromotion.admitBuy(binding, complete) shouldBe CandidatePromotionResult.BoundBuy(binding)
    }

    @Test
    fun `buy binding rejects missing identity or evidence`() {
        val valid = CandidateBuyBinding(
            uid = InstrumentUid("uid-share"), accountId = 42L, accountRef = "main",
            code = "SBER", evidenceIds = setOf("F1"),
        )
        CandidatePromotion.admitBuy(valid.copy(accountId = 0), complete) shouldBe
            CandidatePromotionResult.Rejected("account-required")
        CandidatePromotion.admitBuy(valid.copy(accountRef = ""), complete) shouldBe
            CandidatePromotionResult.Rejected("account-ref-required")
        CandidatePromotion.admitBuy(valid.copy(code = ""), complete) shouldBe
            CandidatePromotionResult.Rejected("instrument-code-required")
        CandidatePromotion.admitBuy(valid.copy(evidenceIds = emptySet()), complete) shouldBe
            CandidatePromotionResult.Rejected("evidence-required")
    }
}
