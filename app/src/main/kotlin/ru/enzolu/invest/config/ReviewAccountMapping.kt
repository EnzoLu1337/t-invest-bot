package ru.enzolu.invest.config

import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.portfolio.AccountKind

/** Resolves the stable A1-style review alias only inside the local application. */
fun resolveReviewAccount(sync: PortfolioSync, reviewAccountRef: String): String? {
    val index = reviewAccountRef.removePrefix("A").toIntOrNull()?.takeIf { it > 0 } ?: return null
    return sync.storedAccounts()
        .filter { it.account.kind == AccountKind.REAL }
        .sortedBy { it.account.id ?: Long.MAX_VALUE }
        .getOrNull(index - 1)?.account?.brokerAccountId
}
