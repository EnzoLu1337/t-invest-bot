package ru.enzolu.invest.digest.analysis

import java.time.Instant
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.heldIssues
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.time.moscowDate

internal data class RegistryChange(val agency: String, val previous: String, val current: String?) : EventEvidence
private data class Issue(val uid: InstrumentUid, val ticker: String, val isin: String, val watched: Boolean)

/** Registry observations are informational. They never grant agency confirmation. */
internal fun ratingEvents(
    history: IssueRatingHistory, accounts: List<AccountSync>, watched: List<Watched>, now: Instant,
): EventScan {
    val held = accounts.flatMap { account ->
        account.heldIssues().map { (uid, isin) -> Issue(uid, account.instruments.getValue(uid).ticker, isin, false) }
    }
    val watch = watched.filter { it.board != "TQOB" && MoexMarket.ofBoard(it.board) == MoexMarket.BONDS && validIsin(it.isin) }
        .map { Issue(it.uid, it.ticker, requireNotNull(it.isin), true) }
    val issues = (held + watch).distinctBy { it.uid }.groupBy { it.isin }
    if (issues.isEmpty()) return EventScan(emptyList(), false)
    val checks = try { history.recent(issues.keys, now) } catch (_: RuntimeException) { emptyMap() }
    val today = now.moscowDate()
    val events = mutableListOf<ResearchEvent>()
    var incomplete = false
    for ((isin, owners) in issues) {
        val issue = owners.singleOrNull()
        val rows = checks[isin].orEmpty().filter { it.isin == isin && it.checkedAt <= now }.sortedByDescending { it.checkedAt }
        val latest = rows.firstOrNull()
        if (issue == null || latest?.rows == null || latest.checkedAt.moscowDate() < today.minusDays(1)) {
            incomplete = true
            continue
        }
        for (agency in latest.rows.orEmpty().map { it.agency }.distinct()) {
            val current = latest.observation(agency)
            if (current == null) {
                incomplete = true
                continue
            }
            if (current.published !in today.minusDays(2)..today) continue
            // Follow repeated observations of this release only. A failed or conflicting check breaks the chain.
            val before = rows.drop(1).map { it.observation(agency) }.dropWhile { sameRelease(it, current) }.firstOrNull()
            val topic = before?.let { transition(it, current) }
            if (topic != null) {
                events += ResearchEvent(issue.uid, issue.ticker, current.published, topic,
                    RegistryChange(agency, requireNotNull(before.grade), current.grade), issue.watched)
            } else if (before == null || before.grade != current.grade) incomplete = true
        }
    }
    return EventScan(events, incomplete)
}

private fun RatingCheck.observation(agency: String): IssueRating? {
    val publications = rows.orEmpty().filter { it.agency == agency }
    val date = publications.maxOfOrNull { it.published } ?: return null
    return publications.singleOrNull { it.published == date }?.takeIf {
        it.objectType == "TBND" && !it.structuredFinance && date <= checkedAt.moscowDate()
    }
}

private fun sameRelease(a: IssueRating?, b: IssueRating) =
    a != null && a.published == b.published && a.action == b.action && a.grade == b.grade

private fun transition(before: IssueRating, current: IssueRating): Topic? {
    if (before.withdrawn || before.published >= current.published) return null
    val previous = before.grade ?: return null
    val old = CreditRating.parse(previous) ?: return null
    val actions = current.action.split(',')
    if (current.withdrawn) return Topic.WITHDRAWAL.takeIf {
        current.grade == null && "UP" !in actions && "DG" !in actions
    }
    val grade = current.grade ?: return null
    val new = CreditRating.parse(grade) ?: return null
    fun scale(text: String, rating: CreditRating) = text.uppercase().replace(rating.grade, "#")
    if (scale(previous, old) != scale(grade, new)) return null
    return when {
        new < old && "DG" in actions && "UP" !in actions -> Topic.DOWNGRADE
        new > old && "UP" in actions && "DG" !in actions -> Topic.UPGRADE
        else -> null
    }
}
