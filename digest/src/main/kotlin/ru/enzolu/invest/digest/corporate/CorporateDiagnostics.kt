package ru.enzolu.invest.digest.corporate

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.corporate.EventDateField
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow

sealed interface CalendarDiagnostic {
    val day: LocalDate

    data class Conflict(override val day: LocalDate, val detectedAt: Instant?) : CalendarDiagnostic
    data class DateMismatch(
        override val day: LocalDate,
        val field: EventDateField,
        val sourceAt: Instant,
        val detectedAt: Instant,
    ) : CalendarDiagnostic
}

/** Raw terms qualify only as warning evidence, never as current terms for a calculation. */
internal fun EventHistory.calendarDiagnostics(
    required: EventWindow,
    scopedRows: List<CorporateRow>,
): List<CalendarDiagnostic> = buildList {
    val scoped = scopedRows.filter { it.day in required }
    val conflicts = scoped.map(CorporateRow::day).toSortedSet().intersect(ambiguous)
    val detected = changes.filter { it.kind == RevisionKind.CONFLICT }.associate { it.day to it.detected }
    conflicts.forEach { add(CalendarDiagnostic.Conflict(it, detected[it])) }

    // Keep an old bad label only if its terms still participate in an unresolved conflict.
    val currentTerms = success?.rows.orEmpty().mapTo(mutableSetOf(), CorporateRow::withoutCreation)
    val scopedTerms = scoped.mapTo(mutableSetOf(), CorporateRow::withoutCreation)
    diagnostics.asSequence().filter { diagnostic ->
        val terms = diagnostic.row.withoutCreation()
        terms in scopedTerms && (diagnostic.row.day in conflicts || terms in currentTerms)
    }.map { CalendarDiagnostic.DateMismatch(it.row.day, it.field, it.at, it.detected) }
        .distinct().forEach(::add)
}

private fun CorporateRow.withoutCreation(): CorporateRow = when (this) {
    is DividendRow -> copy(createdAt = null)
    is ReportRow -> copy(createdAt = null)
}
