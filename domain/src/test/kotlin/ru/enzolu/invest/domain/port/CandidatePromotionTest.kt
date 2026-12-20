package ru.enzolu.invest.domain.port

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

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
}
