package ru.enzolu.invest.digest.decision

import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.InvestmentThesis
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.Stance

/** Use only the nearest confirmed contractual date per issue. No price or exercise assumption. */
internal fun DigestInput.bondWatch(): List<RecommendationDraft> {
    if (!sheet.commentaryAllowed || policy == null) return emptyList()
    val codes = sheet.instruments.associate { it.ref to it.code }
    val start = sheet.capturedAt.minus(MarketDataSync.REFERENCE_MAX_AGE)
    return sheet.facts.mapNotNull { fact ->
        if (fact.metric != FactMetric.EVENT_DATE || fact.source != FactSource.MOEX_ISS) return@mapNotNull null
        val fetched = fact.fetchedAt ?: return@mapNotNull null
        if (fetched <= start || fetched > sheet.capturedAt || fact.date > sheet.date) return@mapNotNull null
        val day = (fact.value as? FactValue.Day)?.date ?: return@mapNotNull null
        if (day <= sheet.date || day > sheet.date.plusDays(14)) return@mapNotNull null
        val ref = fact.instrumentRef ?: return@mapNotNull null
        val uid = instrumentUids[ref] ?: return@mapNotNull null
        val code = codes[ref]?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (sheet.accounts.none { it.ref == fact.accountRef && it.snapshotDate == sheet.date &&
                it.issues.isEmpty() && it.holdings.any { h -> h.instrumentRef == ref && fact.id in h.factIds } })
            return@mapNotNull null
        val offer = when (fact.dimension) {
            "OFFER" -> true
            "MATURITY" -> false
            else -> return@mapNotNull null
        }
        val reason = if (offer) "Условия оферты и срок подачи поручения стоит проверить заранее."
            else "Проверьте срок погашения перед планированием новых покупок."
        val risk = if (offer) "Дата оферты может отличаться от крайнего срока подачи поручения."
            else "Поступление денег на счёт может произойти позже даты погашения."
        RecommendationDraft(uid, code, Advice.WATCH,
            InvestmentThesis(Stance.NEUTRAL, reason, null, 14), day, listOf(fact.id), reason, risk,
            "График биржи не подтверждает зачисление денег.")
    }.sortedWith(compareBy({ it.validUntil }, { it.code }, { it.uid.value }, { it.reason }, { it.evidence.single() }))
        .distinctBy { it.uid }
}
