package ru.enzolu.invest.config

import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.digest.check.ReviewCheckBinding

/** Resolve the cached run binding only against the same active account membership. */
fun resolveReviewAccount(
    sync: PortfolioSync, service: PortfolioReviewService, runId: Long, ref: String, instrumentRef: String,
): ReviewCheckBinding? {
    val suggestion = service.checkSuggestion(runId, ref, instrumentRef) ?: return null
    val active = sync.activeRealAccounts()
    val members = active.mapNotNull { it.id }.toSet()
    val id = service.accountId(runId, ref, members) ?: return null
    val account = active.singleOrNull { it.id == id } ?: return null
    return ReviewCheckBinding(account.brokerAccountId, suggestion, members)
}
