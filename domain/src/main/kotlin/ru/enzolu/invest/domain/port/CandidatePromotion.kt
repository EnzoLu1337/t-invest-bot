package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.instrument.InstrumentUid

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

/** Exact local identity and fact references carried into the recommendation path. */
data class CandidateBuyBinding(
    val uid: InstrumentUid,
    val accountId: Long,
    val accountRef: String,
    val code: String,
    val evidenceIds: Set<String>,
    val instrumentRef: String = uid.value,
) {
    init {
        require(accountId >= 0) { "Account id must not be negative" }
        require(instrumentRef.isNotBlank()) { "Instrument ref must not be blank" }
        require(evidenceIds.none(String::isBlank)) { "Evidence ids must not be blank" }
    }
}

sealed interface CandidatePromotionResult {
    data object Watched : CandidatePromotionResult
    data object Buy : CandidatePromotionResult
    data class BoundBuy(val binding: CandidateBuyBinding) : CandidatePromotionResult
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

    /** Admit a fully checked candidate while preserving identity and evidence for the next path. */
    fun admitBuy(binding: CandidateBuyBinding, evidence: CandidatePromotionEvidence): CandidatePromotionResult {
        val decision = decide(CandidatePromotionAction.BUY, evidence)
        if (decision != CandidatePromotionResult.Buy) return decision
        return when {
            binding.accountId <= 0L -> CandidatePromotionResult.Rejected("account-required")
            binding.accountRef.isBlank() -> CandidatePromotionResult.Rejected("account-ref-required")
            binding.code.isBlank() -> CandidatePromotionResult.Rejected("instrument-code-required")
            binding.evidenceIds.isEmpty() -> CandidatePromotionResult.Rejected("evidence-required")
            else -> CandidatePromotionResult.BoundBuy(binding)
        }
    }
}
