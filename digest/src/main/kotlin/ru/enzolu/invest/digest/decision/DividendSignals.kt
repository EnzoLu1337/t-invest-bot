package ru.enzolu.invest.digest.decision

import java.time.Instant
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.analytics.policy.ConfirmedEvent
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.domain.digest.Commentary
import ru.enzolu.invest.domain.digest.DividendSignal
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.supportsShareCalendar
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.time.moscowDate

internal fun DividendSignal.label() = when (this) {
    DividendSignal.CANCELLED -> "отмену дивиденда"
    DividendSignal.CUT -> "снижение дивиденда"
    DividendSignal.RAISED -> "повышение дивиденда"
}

/** Compare record dates within one UID. Calendar shifts, omissions and first sightings prove no change. */
internal fun dividendSignals(key: CorporateKey, checks: List<CorporateCheck>, asOf: Instant): List<ConfirmedEvent> {
    val history = EventHistory.of(checks.filter { it.key == key }, asOf)
    return history.changes.mapNotNull { revision ->
        val before = revision.previous as? DividendRow ?: return@mapNotNull null
        val after = revision.current as? DividendRow ?: return@mapNotNull null
        if (before.day != after.day || before.type == "Cancelled" || revision.day < revision.detected.moscowDate())
            return@mapNotNull null
        fun DividendRow.ordinary() = amount?.takeIf {
            (type.isBlank() || type == "Regular Cash") && it.currency == CurrencyCode.RUB && it.amount.signum() > 0
        }?.amount
        val signal = when (revision.kind) {
            RevisionKind.CANCELLED -> DividendSignal.CANCELLED
            RevisionKind.CHANGED -> {
                val old = before.ordinary() ?: return@mapNotNull null
                val new = after.ordinary() ?: return@mapNotNull null
                when {
                    new > old -> DividendSignal.RAISED
                    new < old -> DividendSignal.CUT
                    else -> return@mapNotNull null
                }
            }
            else -> return@mapNotNull null
        }
        ConfirmedEvent(key.uid, signal.name, revision.detected)
    }.distinct()
}

internal fun DigestInput.loadDividendSignals(store: CorporateEventsRepository?, commentary: Commentary): DigestInput {
    if (store == null) return this
    val candidates = (commentary as? Commentary.Valid)?.value?.trades.orEmpty()
        .filter { it.onEvent != null || it.invalidateOn != null }
        .mapNotNull { idea ->
            val uid = instrumentUids[idea.instrumentRef] ?: return@mapNotNull null
            uid.takeIf { analyses[idea.accountRef]?.sync?.instruments?.get(uid)?.supportsShareCalendar() == true }
        }
    val tracked = previousRecommendations.filter {
        it.draft.trade?.onEvent != null || it.draft.trade?.invalidateOn != null
    }.map { it.draft.uid }
    val keys = (candidates + tracked).map { CorporateKey(it, CorporateKind.DIVIDEND) }.toSet()
    if (keys.isEmpty()) return this
    val checks = store.history(keys, sheet.capturedAt)
    val coverage = keys.filter { key ->
        val history = EventHistory.of(checks[key].orEmpty().filter { it.key == key }, sheet.capturedAt)
        history.fresh(sheet.date) && history.ambiguous.isEmpty()
    }.mapTo(hashSetOf()) { it.uid }
    return copy(dividendCoverage = coverage, tradeEvents = keys.associate { key ->
        key.uid to dividendSignals(key, checks[key].orEmpty(), sheet.capturedAt)
    })
}
