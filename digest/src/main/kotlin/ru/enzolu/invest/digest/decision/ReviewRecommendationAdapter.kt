package ru.enzolu.invest.digest.decision

import java.time.LocalDate
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.digest.Stance
import ru.enzolu.invest.domain.review.ReviewAction

internal data class ReviewDraft(val accountRef: String, val draft: RecommendationDraft)

/**
 * Converts validated review actions to the existing recommendation history shape.
 *
 * These drafts deliberately carry a block. Local sizing, quote freshness, policy
 * checks and account resolution still have to complete before a trade can exist.
 */
internal fun DigestInput.adaptReviewDecisions(
    request: DecisionRequest,
    decisions: List<ReviewDecision>,
    validUntil: LocalDate = sheet.date.plusDays(30),
): List<ReviewDraft> {
    val input = this
    return buildList {
        decisions.forEach { decision ->
            when (decision.action) {
                ReviewAction.REPLACE -> {
                    addReviewDraft(this, input, request, decision, decision.instrumentRef, Advice.SELL,
                        "REPLACEMENT_PENDING", validUntil)
                    decision.replacementInstrumentRef?.let { incoming ->
                        addReviewDraft(this, input, request, decision, incoming, Advice.BUY,
                            "REPLACEMENT_PENDING", validUntil)
                    }
                }
                ReviewAction.BUY -> addReviewDraft(this, input, request, decision, decision.instrumentRef,
                    Advice.BUY, "REVIEW_ACTION", validUntil)
                ReviewAction.SELL -> addReviewDraft(this, input, request, decision, decision.instrumentRef,
                    Advice.SELL, "REVIEW_ACTION", validUntil)
                ReviewAction.HOLD -> addReviewDraft(this, input, request, decision, decision.instrumentRef,
                    Advice.HOLD, "REVIEW_ACTION", validUntil)
                ReviewAction.WATCH -> addReviewDraft(this, input, request, decision, decision.instrumentRef,
                    Advice.WATCH, "REVIEW_ACTION", validUntil)
                ReviewAction.REBALANCE -> addReviewDraft(this, input, request, decision, decision.instrumentRef,
                    Advice.HOLD, "REBALANCE_ACTION", validUntil)
            }
        }
    }
}

private fun addReviewDraft(
    drafts: MutableList<ReviewDraft>,
    input: DigestInput,
    request: DecisionRequest,
    decision: ReviewDecision,
    instrumentRef: String,
    action: Advice,
    block: String,
    validUntil: LocalDate,
) {
    val uid = input.instrumentUids[instrumentRef] ?: input.candidateBuyContexts[instrumentRef]?.binding?.uid ?: return
    val code = request.instrumentCodes[instrumentRef] ?: input.candidateBuyContexts[instrumentRef]?.binding?.code ?: return
    if (decision.accountRef.isBlank()) return
    val statements = listOf(decision.reason, decision.counterArgument, decision.uncertainty)
    val evidence = statements.flatMap { it.evidence }.distinct()
    val stance = when (action) {
        Advice.BUY -> Stance.POSITIVE
        Advice.SELL -> Stance.NEGATIVE
        else -> Stance.NEUTRAL
    }
    drafts.add(ReviewDraft(
        decision.accountRef,
        RecommendationDraft(
            uid = uid,
            code = code,
            action = action,
            thesis = InvestmentThesis(stance, decision.reason.text, null, 30),
            validUntil = validUntil,
            evidence = evidence,
            reason = decision.reason.text,
            counterArgument = decision.counterArgument.text,
            uncertainty = decision.uncertainty.text,
            blocks = setOf(block),
        ),
    ))
}
