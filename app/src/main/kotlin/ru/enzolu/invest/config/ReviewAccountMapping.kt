package ru.enzolu.invest.config

import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.review.PortfolioReviewService
import ru.enzolu.invest.domain.portfolio.AccountKind

/** Resolve the cached run binding only against the same active account membership. */
fun resolveReviewAccount(sync: PortfolioSync, service: PortfolioReviewService, runId: Long, ref: String): String? {
    val active = sync.storedAccounts().map { it.account }.filter { it.active && it.kind == AccountKind.REAL }
    val id = service.accountId(runId, ref, active.mapNotNull { it.id }.toSet()) ?: return null
    return active.singleOrNull { it.id == id }?.brokerAccountId
}
