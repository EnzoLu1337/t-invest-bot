package ru.enzolu.invest.digest.corporate

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.corporate.DividendIncome
import ru.enzolu.invest.analytics.corporate.DividendMath
import ru.enzolu.invest.analytics.corporate.Estimate
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.Match
import ru.enzolu.invest.analytics.corporate.Ownership
import ru.enzolu.invest.analytics.corporate.Revision
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.time.moscowDate

/** Internal shared observations. Only keys authorized by the account projection are returned in its view. */
internal class CorporateHistories(val byKey: Map<CorporateKey, EventHistory>, val unavailable: Set<CorporateKey>)

internal data class ShareCalendar(
    val timeline: List<TimelineRow> = emptyList(),
    val dividends: List<DividendDetail> = emptyList(),
    val unavailable: Boolean = false,
    val warnings: List<String> = if (unavailable) listOf("Календарь недоступен: не удалось прочитать данные по акциям.") else emptyList(),
    val histories: Map<CorporateKey, EventHistory> = emptyMap(),
    val coverage: Map<CorporateKey, CorporateCoverage> = emptyMap(),
    val revisions: List<DividendRevision> = emptyList(),
    val diagnostics: Map<CorporateKey, List<CalendarDiagnostic>> = emptyMap(),
)

internal fun CalendarAccountSelection.shareCalendar(
    shared: CorporateHistories, asOf: Instant, actions: InstrumentActions?, replay: Lazy<CalendarAccount?>,
): ShareCalendar {
    val today = asOf.moscowDate()
    val upcoming = today..today.plusDays(30)
    val histories = mutableMapOf<CorporateKey, EventHistory>()
    val coverage = mutableMapOf<CorporateKey, CorporateCoverage>()
    val diagnostics = mutableMapOf<CorporateKey, List<CalendarDiagnostic>>()
    val timeline = mutableListOf<TimelineRow>()
    val dividends = mutableListOf<DividendDetail>()
    val revisions = mutableListOf<DividendRevision>()
    val keys = windows.keys + historicalDividendKeys()
    for (key in keys.sortedWith(CORPORATE_KEY_ORDER)) {
        val history = shared.byKey[key] ?: continue
        val collected = windows[key]
        val label = account.label(key.uid)
        val scopedRows: List<CorporateRow>
        val required = when (key.kind) {
            CorporateKind.REPORT -> {
                if (collected == null) continue
                timeline += history.active.filterIsInstance<ReportRow>().filter { it.day in collected && it.day in upcoming }
                    .map { TimelineRow(it.day, DateRole.REPORT, key.uid, label, null,
                        reportPeriod = ReportPeriod(it.year, it.number, it.period)) }
                scopedRows = history.reference
                collected
            }
            CorporateKind.DIVIDEND -> {
                val recent = dividendRevisions(key.uid, history, today)
                val rows = dividendCalendar(key.uid, label, history, recent, asOf, upcoming, actions, replay)
                if (collected == null && recent.isEmpty() && rows.details.isEmpty()) continue
                revisions += recent.map { DividendRevision(key.uid, label, it) }
                dividends += rows.details
                timeline += rows.timeline
                scopedRows = rows.details.map(DividendDetail::row) + recent.flatMap { listOfNotNull(it.previous, it.current) }
                // With no collection window, check only the dates in scope independently of the notices.
                collected ?: rows.requiredDates.takeIf { it.isNotEmpty() }?.let { EventWindow(it.min(), it.max()) }
            }
        }
        histories[key] = history
        if (required == null) continue
        val issues = history.calendarDiagnostics(required, scopedRows)
        if (issues.isNotEmpty()) diagnostics[key] = issues
        coverage[key] = history.coverage(required, issues.isNotEmpty())
    }
    return ShareCalendar(
        timeline = timeline,
        dividends = dividends.sortedWith(compareBy({ it.row.day }, { it.uid.value })),
        warnings = exclusionWarnings() + if (keys.any { it in shared.unavailable }) {
            listOf("Не удалось прочитать изменения по ранее проданным акциям.")
        } else emptyList(),
        histories = histories,
        coverage = coverage,
        revisions = revisions.sortedWith(compareBy({ it.revision.day }, { it.uid.value }, { it.revision.detected }, { it.revision.kind })),
        diagnostics = diagnostics,
    )
}

private fun CalendarAccountSelection.dividendRevisions(uid: InstrumentUid, history: EventHistory, today: LocalDate): List<Revision> {
    val from = today.minusDays(13)
    return history.changes.mapNotNull { revision ->
        if (revision.detected.moscowDate() !in from..today) return@mapNotNull null
        fun inScope(row: DividendRow) = includesDividendRevision(uid, row, revision.detected)
        val prior = (revision.previous as? DividendRow)?.takeIf(::inScope)
        val current = (revision.current as? DividendRow)?.takeIf(::inScope)
        when {
            prior != null || current != null -> revision.copy(previous = prior,
                current = current ?: (revision.current as? DividendRow).takeIf { revision.kind == RevisionKind.CANCELLED })
            revision.previous == null && revision.current == null && history.reference.filterIsInstance<DividendRow>()
                .any { it.day == revision.day && inScope(it) } -> revision
            else -> null
        }
    }
}

private data class DividendCalendar(
    val details: List<DividendDetail>,
    val timeline: List<TimelineRow>,
    val requiredDates: Set<LocalDate>,
)

private fun CalendarAccountSelection.dividendCalendar(
    uid: InstrumentUid,
    label: String,
    history: EventHistory,
    revisions: List<Revision>,
    asOf: Instant,
    upcoming: ClosedRange<LocalDate>,
    actions: InstrumentActions?,
    replay: Lazy<CalendarAccount?>,
): DividendCalendar {
    val raw = history.reference.filterIsInstance<DividendRow>()
    val activeByDay = history.active.filterIsInstance<DividendRow>().associateBy { it.day }
    val seenByDay = history.success?.rows.orEmpty().filterIsInstance<DividendRow>().groupBy { it.day }
    fun priorCancellationTerms(row: DividendRow) = history.changes.asReversed().firstNotNullOfOrNull { revision ->
        (revision.previous as? DividendRow).takeIf { revision.kind == RevisionKind.CANCELLED && revision.isDisplayEvidence(row) }
    }
    val ledger = account.current?.snapshot?.let { Ownership(uid, it, account.history, account.known, account.operations, actions) }
    val snapshotFresh = account.snapshotCoverage(asOf) == CalendarSnapshotCoverage.FRESH
    val window = dividendWindow(uid)
    val estimates = mutableMapOf<DividendRow, Estimate>()
    fun estimate(row: DividendRow): Estimate? {
        if (ledger == null || row.paymentDay() == null || !history.fresh(row.day)) return null
        return estimates.getOrPut(row) {
            val day = row.lastBuy?.providerDate()
            val missing = day != null && day < asOf.moscowDate() && account.history.none { it.tradingDate == day }
            if (!missing) return@getOrPut DividendMath.estimate(row, ledger, asOf)
            val full = replay.value ?: return@getOrPut Estimate(EstimateBasis.INCOMPLETE)
            DividendMath.estimate(row, ledger.copy(prior = full.history, operations = full.operations,
                known = full.known, fullLedger = true), asOf)
        }
    }
    // A verified past holding may keep an already checked sold instrument visible, never a future one.
    fun inScope(row: DividendRow): Boolean = includesStoredDividend(uid, row) ||
        (row.day in window && row.lastBuy?.providerDate()?.let { it < asOf.moscowDate() } == true &&
            activeByDay[row.day] == row && estimate(row)?.basis == EstimateBasis.RECONSTRUCTED)
    val requiredRows = raw.filterTo(mutableSetOf()) { row ->
        inScope(activeByDay[row.day] ?: row) ||
            (row.type == CANCELLED && priorCancellationTerms(row)?.let { includesStoredDividend(uid, it) } == true)
    }
    val visible = raw.filter { row -> row in requiredRows || revisions.any { it.isDisplayEvidence(row) } }
    fun active(row: DividendRow): DividendRow? = activeByDay[row.day]?.takeIf {
        inScope(it) && seenByDay[row.day].orEmpty().any { seen -> seen.sameTerms(row) }
    }
    visible.forEach { row -> active(row)?.let(::estimate) }
    // Uncertain alternatives, including an undated candidate and disputed key dates, must still block links.
    // Only a scoped, active, masked row supplies an estimate. Disappeared terms are not a current candidate,
    // except for unresolved alternatives or when an older check is all the source could provide.
    val competitors = raw.asSequence().filter { row ->
        (row.day in window || (row.at.providerDate() == null && row.at.moscowDate() in window)) &&
            (row.day in history.ambiguous || row.day in seenByDay || history.latest?.window?.contains(row.day) != true)
    }.map { row -> activeByDay[row.day] ?: row }.distinct().toList()
    val unconfirmed = competitors.filterTo(mutableSetOf()) { it.type == CANCELLED && !history.confirmsCancellation(it) }
    val matches = if (ledger == null || !snapshotFresh) emptyMap() else {
        DividendIncome.links(competitors, estimates, ledger, unconfirmed) { creditDay ->
            // A record after the credit cannot compete. But any unchecked record in the account window up to
            // that day could describe the credit, even when the selected row itself is fresh.
            history.fresh(window.from) && history.fresh(minOf(window.through, creditDay))
        }
    }
    val timeline = mutableListOf<TimelineRow>()
    val details = visible.map { row ->
        val terms = active(row)
        val link = terms?.let(matches::get)
        val hasEarlyCredit = terms != null && ledger != null && link?.credit == null && DividendIncome.hasEarlyCredit(terms, ledger)
        val match = when {
            history.confirmsCancellation(row) -> Match.NO_LINK
            terms == null || hasEarlyCredit -> Match.UNRESOLVED
            terms.paymentDay()?.let { maxOf(terms.day, it.minusDays(7)) > asOf.moscowDate() } == true -> Match.NO_LINK
            !snapshotFresh -> Match.UNRESOLVED
            else -> link?.match ?: Match.UNRESOLVED
        }
        val estimate = terms?.let(estimates::get) ?: Estimate(
            if (ledger == null && terms?.paymentDay() != null) EstimateBasis.MISSING_SNAPSHOT else EstimateBasis.TERMS,
        )
        val shown = when {
            estimate.basis == EstimateBasis.LEDGER_ONLY -> Estimate(EstimateBasis.MISSING_SNAPSHOT)
            match != Match.NO_LINK || estimate.basis == EstimateBasis.RECONSTRUCTED && !snapshotFresh -> estimate.copy(amount = null)
            else -> estimate
        }
        if (terms != null) timeline += timeline(uid, label, terms, shown, upcoming)
        val detail = if (estimate.basis == EstimateBasis.LEDGER_ONLY) estimate.copy(amount = null) else shown
        DividendDetail(uid, label, row, detail, match, history, link?.credit, hasEarlyCredit = hasEarlyCredit)
    }
    return DividendCalendar(details, timeline, requiredRows.mapTo(mutableSetOf(), DividendRow::day))
}

private fun timeline(
    uid: InstrumentUid,
    label: String,
    row: DividendRow,
    estimate: Estimate,
    upcoming: ClosedRange<LocalDate>,
): List<TimelineRow> = buildList {
    fun addRow(date: LocalDate?, role: DateRole) {
        if (date == null || date !in upcoming) return
        val paymentEstimate = estimate.takeIf { role == DateRole.PAYMENT }
        add(TimelineRow(date, role, uid, label, paymentEstimate?.amount, row.amount,
            estimate = paymentEstimate, dividendRecordDate = row.day))
    }
    addRow(row.lastBuy?.providerDate()?.takeIf { it <= row.day }, DateRole.LAST_BUY)
    addRow(row.day, DateRole.RECORD)
    addRow(row.paymentDay(), DateRole.PAYMENT)
}

private fun DividendRow.paymentDay() = payment?.providerDate()?.takeIf { it >= day }

private fun DividendRow.sameTerms(other: DividendRow) = copy(createdAt = null) == other.copy(createdAt = null)

private fun EventHistory.confirmsCancellation(row: DividendRow): Boolean =
    row.type == CANCELLED && row.at.providerDate() != null && row.day !in ambiguous &&
        success?.rows.orEmpty().filterIsInstance<DividendRow>().any { it.sameTerms(row) }

private fun Revision.isDisplayEvidence(row: DividendRow): Boolean = when (kind) {
    RevisionKind.MISSING -> (previous as? DividendRow)?.sameTerms(row) == true
    RevisionKind.CANCELLED -> (current as? DividendRow)?.sameTerms(row) == true
    else -> false
}

private fun CalendarAccountSelection.exclusionWarnings(): List<String> = excluded.values.groupingBy { it }.eachCount()
    .toSortedMap().map { (reason, count) ->
        val label = when (reason) {
            CalendarExclusion.UNRESOLVED -> "нет данных в справочнике"
            CalendarExclusion.UNSUPPORTED -> "инструменты вне охвата"
            CalendarExclusion.SHORT -> "короткие позиции"
        }
        "Акции вне календаря ($label): $count." + when (reason) {
            CalendarExclusion.UNSUPPORTED -> " Охват: обычные и привилегированные акции TQBR в RUB."
            else -> ""
        }
    }

private const val CANCELLED = "Cancelled"
private val CORPORATE_KEY_ORDER = compareBy<CorporateKey>({ it.uid.value }, { it.kind })
