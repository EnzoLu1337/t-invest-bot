package ru.enzolu.invest.analytics.corporate

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import java.util.Collections
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.time.moscowDate

enum class RevisionKind { NEW, CHANGED, CANCELLED, MISSING, CONFLICT }

data class Revision(
    val day: LocalDate,
    val detected: Instant,
    val kind: RevisionKind,
    val previous: CorporateRow?,
    val current: CorporateRow?,
)

enum class EventDateField { RECORD, LAST_BUY, PAYMENT, DECLARED, REPORT }

/** UTC and Moscow dates disagree for [at]. [detected] is the first check that observed these terms. */
data class EventDiagnostic(
    val row: CorporateRow,
    val field: EventDateField,
    val at: Instant,
    val detected: Instant,
)

/** A read-only fold of checks for one UID and kind, as known at [asOf]. */
class EventHistory private constructor(
    private val asOf: Instant,
    val latest: CorporateCheck?,
    val success: CorporateCheck?,
    eligible: List<CorporateRow>,
    reference: List<CorporateRow>,
    changes: List<Revision>,
    ambiguous: Set<LocalDate>,
    diagnostics: List<EventDiagnostic>,
) {
    /** Fresh, unambiguous observations with disputed optional dates masked as null. */
    val active: List<CorporateRow> = Collections.unmodifiableList(eligible.filter { fresh(it.day) })

    /** Raw last observations per key plus unresolved original terms; not evidence of current listing. */
    val reference: List<CorporateRow> = Collections.unmodifiableList(reference)
    val changes: List<Revision> = Collections.unmodifiableList(changes)

    /** Covered dates with conflicting observations or identity; optional-date diagnostics alone do not count. */
    val ambiguous: Set<LocalDate> = Collections.unmodifiableSet(ambiguous)
    val diagnostics: List<EventDiagnostic> = Collections.unmodifiableList(diagnostics)

    fun fresh(day: LocalDate): Boolean = latest?.let {
        it.failure == null && day in it.window && it.completedAt <= asOf &&
            it.completedAt > asOf.minus(Duration.ofHours(36))
    } == true

    companion object {
        fun of(checks: List<CorporateCheck>, asOf: Instant): EventHistory {
            val visible = checks.filter { it.completedAt <= asOf }
                .sortedWith(compareBy(CorporateCheck::completedAt, CorporateCheck::id))
            val latest = visible.lastOrNull()
            require(visible.all { it.key == latest?.key }) { "Expected checks for one corporate key" }

            val lastObserved = mutableMapOf<EventKey, Observation>()
            val revisions = mutableListOf<Revision>()
            val diagnostics = linkedMapOf<Pair<CorporateRow, EventDateField>, EventDiagnostic>()
            var shifts = emptyList<PossibleShift>()
            var previous: Batch? = null
            for (check in visible) {
                val current = Batch(check, check.rows ?: continue)
                previous?.let { prior ->
                    val differences = prior.differences(current)
                    differences.mapNotNullTo(revisions) { it.revision(check.completedAt, lastObserved[it.key]) }
                    val removed = differences.filter { it.after == null && it.before?.possibleDividend == true }
                    val added = differences.filter { it.before == null && it.after?.possibleDividend == true }
                    if (removed.isNotEmpty() && added.isNotEmpty()) {
                        shifts = joinShifts(shifts, removed, added, check.completedAt, revisions)
                    }
                }
                for (group in current.groups.values) {
                    for (diagnostic in group.diagnostics) {
                        diagnostics.putIfAbsent(diagnostic.row.terms() to diagnostic.field, diagnostic)
                    }
                }
                lastObserved.putAll(current.groups)
                shifts = shifts.filterNot { it.resolvedIn(current, lastObserved) }
                previous = current
            }

            val groups = previous?.groups.orEmpty()
            val success = previous?.check
            val shifted = shifts.flatMapTo(mutableSetOf()) { it.unresolvedDays(lastObserved) }
            val ambiguous = lastObserved.filterValues { it.conflicting }.keys.mapTo(shifted.toSortedSet()) { it.day }
                .filterTo(sortedSetOf()) { success?.window?.contains(it) == true }
            val eligible = groups.entries.sortedWith(compareBy(KEY_ORDER) { it.key }).mapNotNull { (key, group) ->
                group.eligible?.takeUnless { key.day in shifted }?.let { group.withUsableDates(it) }
            }
            val reference = (lastObserved.values + shifts.flatMap { it.originals.values })
                .flatMap { it.variants.values }.distinctBy { it.terms() }.sortedBy { it.day }
            return EventHistory(asOf, latest, success, eligible, reference, revisions, ambiguous, diagnostics.values.toList())
        }
    }
}

private const val CANCELLED = "Cancelled"

private data class EventKey(val day: LocalDate, val year: Int? = null, val number: Int? = null, val period: String? = null)

private val KEY_ORDER = compareBy(EventKey::day, EventKey::year, EventKey::number, EventKey::period)

private fun CorporateRow.key(): EventKey = when (this) {
    is DividendRow -> EventKey(day)
    is ReportRow -> EventKey(day, year, number, period)
}

private fun CorporateRow.terms(): CorporateRow = when (this) {
    is DividendRow -> copy(createdAt = null)
    is ReportRow -> copy(createdAt = null)
}

private fun CorporateRow.dateDiagnostics(detected: Instant): List<EventDiagnostic> {
    val fields = when (this) {
        is DividendRow -> listOf(EventDateField.RECORD to at, EventDateField.LAST_BUY to lastBuy,
            EventDateField.PAYMENT to payment, EventDateField.DECLARED to declared)
        is ReportRow -> listOf(EventDateField.REPORT to at)
    }
    return fields.mapNotNull { (field, timestamp) ->
        timestamp?.takeIf { it.atOffset(UTC).toLocalDate() != it.moscowDate() }
            ?.let { EventDiagnostic(this, field, it, detected) }
    }
}

private data class Observation(
    val variants: Map<CorporateRow, CorporateRow>,
    val diagnostics: List<EventDiagnostic>,
    val dateAlias: Boolean = false,
) {
    val single = variants.values.singleOrNull()
    val conflicting = variants.size > 1 || dateAlias ||
        diagnostics.any { it.field == EventDateField.RECORD || it.field == EventDateField.REPORT }
    val cancelled = !conflicting && (single as? DividendRow)?.type == CANCELLED
    val eligible = single?.takeUnless { conflicting || cancelled }
    val possibleDividend = !cancelled && variants.values.any { it is DividendRow }

    fun withUsableDates(row: CorporateRow): CorporateRow {
        if (row !is DividendRow || diagnostics.isEmpty()) return row
        val disputed = diagnostics.map { it.field }.toSet()
        return row.copy(
            lastBuy = row.lastBuy.takeUnless { EventDateField.LAST_BUY in disputed },
            payment = row.payment.takeUnless { EventDateField.PAYMENT in disputed },
            declared = row.declared.takeUnless { EventDateField.DECLARED in disputed },
        )
    }
}

private class Batch(val check: CorporateCheck, rows: List<CorporateRow>) {
    val groups: Map<EventKey, Observation> = run {
        val observed = rows.groupBy { it.key() }.mapValues { (_, rowsForKey) ->
            val variants = rowsForKey.associateBy { it.terms() }
            Observation(variants, variants.values.flatMap { it.dateDiagnostics(check.completedAt) })
        }
        // A disputed key date can also be the same event as a clean observation on its Moscow date.
        val aliases = observed.values.flatMap { it.diagnostics }.mapNotNullTo(mutableSetOf()) { diagnostic ->
            when (diagnostic.field) {
                EventDateField.RECORD, EventDateField.REPORT -> diagnostic.row.key().copy(day = diagnostic.at.moscowDate())
                else -> null
            }
        }
        observed.mapValues { (key, observation) ->
            if (key in aliases) observation.copy(dateAlias = true) else observation
        }
    }

    fun differences(next: Batch): List<Difference> = (groups.keys + next.groups.keys).asSequence()
        .filter { it.day in check.window && it.day in next.check.window }
        .sortedWith(KEY_ORDER)
        .map { Difference(it, groups[it], next.groups[it]) }
        .filter { it.before?.variants?.keys != it.after?.variants?.keys || it.before?.conflicting != it.after?.conflicting }
        .toList()
}

private data class Difference(val key: EventKey, val before: Observation?, val after: Observation?) {
    fun revision(at: Instant, lastObserved: Observation?): Revision? {
        val kind = when {
            after == null -> if (before?.cancelled == true) return null else RevisionKind.MISSING
            after.conflicting -> RevisionKind.CONFLICT
            after.cancelled -> if (lastObserved?.cancelled == true) return null else RevisionKind.CANCELLED
            before == null -> RevisionKind.NEW
            else -> RevisionKind.CHANGED
        }
        val previousRow = before?.single ?: lastObserved?.single.takeIf { kind == RevisionKind.CANCELLED }
        val currentRow = after?.single
        if (kind == RevisionKind.CHANGED && before?.conflicting == false &&
            previousRow is DividendRow && currentRow is DividendRow &&
            previousRow.copy(close = null, createdAt = null) == currentRow.copy(close = null, createdAt = null)
        ) return null
        return Revision(key.day, at, kind, previousRow, currentRow)
    }
}

/** No provider ID links dates. Connected alternatives can overlap or shift again before resolution. */
private data class PossibleShift(val days: Set<LocalDate>, val originals: Map<LocalDate, Observation>) {
    // Retain cancelled dates while other alternatives remain unresolved; they can reappear as live terms.
    fun unresolvedDays(lastObserved: Map<EventKey, Observation>): Set<LocalDate> =
        days.filterTo(mutableSetOf()) { lastObserved[EventKey(it)]?.cancelled != true }

    fun resolvedIn(batch: Batch, lastObserved: Map<EventKey, Observation>): Boolean {
        val remaining = unresolvedDays(lastObserved)
        if (remaining.size < 2) return true
        return remaining.any { it in originals } && remaining.all { day ->
            val current = batch.groups[EventKey(day)]
            val original = originals[day]
            day in batch.check.window && if (original == null) {
                current == null
            } else {
                val terms = original.eligible?.terms()
                terms != null && current?.eligible?.terms() == terms
            }
        }
    }
}

private fun joinShifts(
    shifts: List<PossibleShift>,
    removed: List<Difference>,
    added: List<Difference>,
    at: Instant,
    revisions: MutableList<Revision>,
): List<PossibleShift> {
    val alternatives = removed + added
    val days = alternatives.mapTo(mutableSetOf()) { it.key.day }
    val (linked, unrelated) = shifts.partition { shift -> shift.days.any { it in days } }
    val linkedDays = linked.flatMapTo(mutableSetOf()) { it.days }
    val originals = linked.flatMap { it.originals.entries }.associate { it.toPair() }.toMutableMap()
    for (difference in removed) {
        if (difference.key.day !in linkedDays) {
            originals[difference.key.day] = checkNotNull(difference.before)
        }
    }
    for (difference in alternatives) {
        if (difference.key.day !in linkedDays && difference.after?.conflicting != true) {
            revisions += Revision(difference.key.day, at, RevisionKind.CONFLICT,
                difference.before?.single, difference.after?.single)
        }
    }
    return unrelated + PossibleShift(linkedDays + days, originals)
}
