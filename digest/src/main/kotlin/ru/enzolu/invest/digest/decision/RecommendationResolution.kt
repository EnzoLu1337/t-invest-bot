package ru.enzolu.invest.digest.decision

import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.TradeIdea
import ru.enzolu.invest.domain.instrument.InstrumentUid

internal data class RecommendationResolution(
    val historyRows: List<RecommendationDraft>,
    val conflicts: Set<InstrumentUid>,
)

private data class Proposal(val uid: InstrumentUid, val action: Advice, val accountRef: String)

/** Remove incompatible proposals before sizing. A rejected sale must never finance a different purchase. */
internal fun DigestInput.conflictingProposals(ideas: List<TradeIdea>, review: List<ReviewDraft>): Set<InstrumentUid> {
    val trades = ideas.mapNotNull { idea ->
        val uid = instrumentUids[idea.instrumentRef] ?: candidateBuyContexts[idea.instrumentRef]?.binding?.uid
            ?: return@mapNotNull null
        Proposal(uid, Advice.valueOf(idea.side.name), idea.accountRef)
    }
    val proposals = trades + review.map { Proposal(it.draft.uid, it.draft.action, it.accountRef) }
    val conflicts = proposals.distinct().groupBy { it.uid }.filterValues { it.size > 1 }.keys
    // A replacement is a linked proposal. Its separate legs cannot authorize independent trades.
    val replacements = review.filter { "REPLACEMENT_PENDING" in it.draft.blocks }.map { it.draft.uid }.toSet()
    return conflicts + trades.map { it.uid }.filter { it in replacements }
}

/** Keep all original review text in the archive and publish at most one lifecycle row per UID. */
internal fun resolveRecommendations(
    rows: List<RecommendationDraft>,
    reminders: List<RecommendationDraft>,
): RecommendationResolution {
    val conflicts = mutableSetOf<InstrumentUid>()
    val decisions = rows.groupBy { it.uid }
    val standalone = reminders.filterNot { it.uid in decisions }.groupBy { it.uid }
    val history = (decisions + standalone).mapNotNull { (uid, proposals) ->
        val unique = proposals.distinct()
        // Preserve the local assessment, including any concrete block, over matching commentary.
        val assessed = unique.singleOrNull { "REVIEW_ACTION" !in it.blocks }
        val selected = unique.singleOrNull() ?: assessed?.takeIf { candidate ->
            unique.all { it.action == candidate.action && it.code == candidate.code }
        }
        if (selected == null) conflicts += uid
        selected
    }
    return RecommendationResolution(history, conflicts)
}
