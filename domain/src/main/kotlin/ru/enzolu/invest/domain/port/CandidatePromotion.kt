package ru.enzolu.invest.domain.port

/** Local guard for promoting an outside-portfolio candidate. No single score can satisfy it. */
enum class CandidatePromotionAction { WATCH, BUY, REJECT }

data class CandidatePromotionEvidence(
    val researched: Boolean,
    val valuationVerified: Boolean,
    val supportVerified: Boolean,
    val profileComplete: Boolean,
    val proFormaAccepted: Boolean,
    val held: Boolean,
)

sealed interface CandidatePromotionResult {
    data object Watched : CandidatePromotionResult
    data object Buy : CandidatePromotionResult
    data class Rejected(val reason: String) : CandidatePromotionResult
}

object CandidatePromotion {
    fun decide(action: CandidatePromotionAction, evidence: CandidatePromotionEvidence): CandidatePromotionResult = when (action) {
        CandidatePromotionAction.REJECT -> CandidatePromotionResult.Rejected("decision-rejected")
        CandidatePromotionAction.WATCH -> CandidatePromotionResult.Watched
        CandidatePromotionAction.BUY -> when {
            evidence.held -> CandidatePromotionResult.Rejected("held-instrument")
            !evidence.researched -> CandidatePromotionResult.Rejected("research-required")
            !evidence.valuationVerified -> CandidatePromotionResult.Rejected("valuation-required")
            !evidence.supportVerified -> CandidatePromotionResult.Rejected("verified-support-required")
            !evidence.profileComplete -> CandidatePromotionResult.Rejected("complete-profile-required")
            !evidence.proFormaAccepted -> CandidatePromotionResult.Rejected("pro-forma-blocked")
            else -> CandidatePromotionResult.Buy
        }
    }
}
