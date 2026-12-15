package ru.enzolu.invest.analytics.corporate

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

class EventHistoryTest {
    private val t = Instant.parse("2026-12-13T00:00:00Z")
    private val window = EventWindow(LocalDate.parse("2026-12-13"), LocalDate.parse("2026-12-20"))
    private val key = CorporateKey(InstrumentUid("share"), CorporateKind.DIVIDEND)
    private val row = DividendRow(t, Money.of("11.09", CurrencyCode.RUB), payment = t.plusSeconds(86400))
    private val first = CorporateCheck(key, window, t, t, listOf(row))

    @Test
    fun `empty overlapping success observes disappearance not cancellation`() {
        val empty = first.copy(attemptedAt=t.plusSeconds(1), completedAt=t.plusSeconds(1), rows=emptyList())
        EventHistory.of(listOf(first), t).changes shouldBe emptyList<Revision>()
        val history = EventHistory.of(listOf(first, empty), empty.completedAt)
        history.active shouldBe emptyList<CorporateRow>()
        history.changes.single().kind shouldBe RevisionKind.MISSING
        history.changes.single() shouldBe Revision(row.day, empty.completedAt, RevisionKind.MISSING, row, null)
        history.fresh(row.day) shouldBe true
    }

    @Test
    fun `same day terms replace original across failed checks`() {
        val failed = first.copy(attemptedAt = t.plusSeconds(1), completedAt = t.plusSeconds(1),
            rows = null, failure = CorporateFailure.INVALID)
        val corrected = row.copy(amount = Money.of("12.09", CurrencyCode.RUB))
        val updated = check(2, corrected)

        val history = EventHistory.of(listOf(updated, failed, first), updated.completedAt)

        history.active shouldBe listOf(corrected)
        history.changes shouldBe listOf(Revision(row.day, updated.completedAt, RevisionKind.CHANGED, row, corrected))
    }

    @Test
    fun `completed time and check id select latest without lookahead`() {
        val earlier = check(1, row.copy(amount = null)).copy(id = 11)
        val later = check(1, row.copy(amount = Money.of("12", CurrencyCode.RUB))).copy(id = 12)
        val future = check(2).copy(id = 13)
        val history = EventHistory.of(listOf(future, later, first, earlier), later.completedAt)

        history.latest shouldBe later
        history.success shouldBe later
        history.active shouldBe later.rows
        history.changes.map { it.current } shouldBe listOf(earlier.rows!!.single(), later.rows!!.single())
    }

    @Test
    fun `failed latest check preserves successful rows for reference only`() {
        val failed = first.copy(attemptedAt = t.plusSeconds(1), completedAt = t.plusSeconds(1),
            rows = null, failure = CorporateFailure.UNAVAILABLE)
        val history = EventHistory.of(listOf(first, failed), failed.completedAt)

        history.latest shouldBe failed
        history.success shouldBe first
        history.fresh(row.day) shouldBe false
        history.active shouldBe emptyList<CorporateRow>()
        history.reference shouldBe listOf(row)
        history.changes shouldBe emptyList<Revision>()
    }

    @Test
    fun `coverage expires at exactly 36 hours and never extends beyond window`() {
        val cutoff = t.plus(Duration.ofHours(36))
        val fresh = EventHistory.of(listOf(first), cutoff.minusNanos(1))
        fresh.fresh(row.day) shouldBe true
        fresh.fresh(window.through) shouldBe true
        fresh.fresh(window.through.plusDays(1)) shouldBe false
        fresh.active shouldBe listOf(row)

        val stale = EventHistory.of(listOf(first), cutoff)
        stale.fresh(row.day) shouldBe false
        stale.active shouldBe emptyList<CorporateRow>()
        stale.reference shouldBe listOf(row)
    }

    @Test
    fun `future only check leaves history unchecked`() {
        val history = EventHistory.of(listOf(first), t.minusNanos(1))

        history.latest shouldBe null
        history.success shouldBe null
        history.fresh(row.day) shouldBe false
        history.active shouldBe emptyList<CorporateRow>()
    }

    @Test
    fun `history rejects mixed keys`() {
        val another = first.copy(key = key.copy(uid = InstrumentUid("other")))

        shouldThrow<IllegalArgumentException> { EventHistory.of(listOf(first, another), t) }
    }

    @Test
    fun `moving window neither reports age out nor claims a new event outside previous window`() {
        val outside = row.copy(at = Instant.parse("2026-12-21T00:00:00Z"))
        val rolled = check(1).copy(window = EventWindow(window.from.plusDays(1), outside.day), rows = listOf(outside))
        val history = EventHistory.of(listOf(first, rolled), rolled.completedAt)

        history.changes shouldBe emptyList<Revision>()
        history.ambiguous shouldBe emptySet<LocalDate>()
        history.active shouldBe listOf(outside)
        history.reference.toSet() shouldBe setOf(row, outside)
        history.fresh(row.day) shouldBe false
    }

    @Test
    fun `new date in overlapping coverage is new without a disappearance`() {
        val other = row.copy(at = t.plusSeconds(86400))
        val updated = check(1, row, other)
        val history = EventHistory.of(listOf(first, updated), updated.completedAt)

        history.changes shouldBe listOf(Revision(other.day, updated.completedAt, RevisionKind.NEW, null, other))
        history.active.toSet() shouldBe setOf(row, other)
    }

    @Test
    fun `only metadata changes are neither revisions nor competing terms`() {
        val updated = row.copy(createdAt = t.minusSeconds(3600))
        val duplicateMetadata = row.copy(createdAt = t.plusSeconds(60))
        val retried = check(1, updated, updated, duplicateMetadata)
        val history = EventHistory.of(listOf(first, retried), retried.completedAt)

        history.changes shouldBe emptyList<Revision>()
        history.ambiguous shouldBe emptySet<LocalDate>()
        history.diagnostics shouldBe emptyList<EventDiagnostic>()
        history.active.single().copyWithoutCreation() shouldBe row
        history.reference shouldBe history.active
        history.success?.rows shouldBe listOf(updated, updated, duplicateMetadata)
    }

    @Test
    fun `a changed reference close updates evidence without announcing changed dividend terms`() {
        val original = row.copy(close = Money.of("100", CurrencyCode.RUB))
        val refreshed = row.copy(close = Money.of("101", CurrencyCode.RUB), createdAt = t)
        val before = check(0, original)
        val after = check(1, refreshed)
        val history = EventHistory.of(listOf(before, after), after.completedAt)

        history.changes shouldBe emptyList<Revision>()
        history.active shouldBe listOf(refreshed)
        history.reference shouldBe listOf(refreshed)
    }

    @Test
    fun `competing reference closes in one check remain ambiguous for price comparisons`() {
        val firstClose = row.copy(close = Money.of("100", CurrencyCode.RUB))
        val secondClose = row.copy(close = Money.of("101", CurrencyCode.RUB))
        val before = check(0, firstClose)
        val conflict = check(1, firstClose, secondClose)
        val history = EventHistory.of(listOf(before, conflict), conflict.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.reference.toSet() shouldBe setOf(firstClose, secondClose)
        history.ambiguous shouldBe setOf(row.day)
        history.changes.single().kind shouldBe RevisionKind.CONFLICT
    }

    @Test
    fun `competing same day amounts retain all rows and emit conflict once`() {
        val other = row.copy(amount = Money.of("12", CurrencyCode.RUB))
        val conflict = check(1, other, row)
        val repeated = check(2, row.copy(createdAt = t), other)
        val history = EventHistory.of(listOf(first, conflict, repeated), repeated.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day)
        history.reference.toSet() shouldBe repeated.rows!!.toSet()
        history.changes.single().kind shouldBe RevisionKind.CONFLICT
        history.changes.single().detected shouldBe conflict.completedAt
        history.changes.single().previous shouldBe row
    }

    @Test
    fun `baseline conflicts and cancellations are visible without alerts`() {
        val cancelled = row.copy(type = "Cancelled")
        val conflict = row.copy(at = t.plusSeconds(86400))
        val baseline = check(0, cancelled, conflict, conflict.copy(amount = null))
        val history = EventHistory.of(listOf(baseline), t)

        history.active shouldBe emptyList<CorporateRow>()
        history.reference.toSet() shouldBe baseline.rows!!.toSet()
        history.ambiguous shouldBe setOf(conflict.day)
        history.changes shouldBe emptyList<Revision>()
    }

    @Test
    fun `singleton explicit cancellation wins over following absence`() {
        val cancelled = row.copy(type = "Cancelled", amount = null, payment = null)
        val marker = check(1, cancelled)
        val empty = check(2)
        val history = EventHistory.of(listOf(first, marker, empty), empty.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.reference shouldBe listOf(cancelled)
        history.changes shouldBe listOf(Revision(row.day, marker.completedAt, RevisionKind.CANCELLED, row, cancelled))
    }

    @Test
    fun `cancellation competing with live terms is only a conflict`() {
        val cancelled = row.copy(type = "Cancelled")
        val conflict = check(1, row, cancelled)
        val history = EventHistory.of(listOf(first, conflict), conflict.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day)
        history.changes.single().kind shouldBe RevisionKind.CONFLICT
    }

    @Test
    fun `report period retains different dates and groups different periods on same day separately`() {
        val report = ReportRow(t, 2026, 4, "QUARTER")
        val later = report.copy(at = t.plusSeconds(86400))
        val otherPeriod = report.copy(number = 12, period = "YEAR")
        val reports = first.copy(key = key.copy(kind = CorporateKind.REPORT), rows = listOf(report, later, otherPeriod))
        val updated = reports.copy(attemptedAt = t.plusSeconds(1), completedAt = t.plusSeconds(1), rows = listOf(later, otherPeriod))

        EventHistory.of(listOf(reports), t).active.toSet() shouldBe setOf(report, later, otherPeriod)
        val history = EventHistory.of(listOf(reports, updated), updated.completedAt)
        history.active.toSet() shouldBe setOf(later, otherPeriod)
        history.changes shouldBe listOf(Revision(report.day, updated.completedAt, RevisionKind.MISSING, report, null))
    }

    @Test
    fun `shift keeps original and new dates unresolved across identical checks`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val shifted = check(1, moved)
        val repeated = check(2, moved.copy(createdAt = t))
        val history = EventHistory.of(listOf(first, shifted, repeated), repeated.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, moved.day)
        history.reference.toSet() shouldBe setOf(row, repeated.rows!!.single())
        history.changes.map { it.day to it.kind }.toSet() shouldBe setOf(
            row.day to RevisionKind.MISSING, moved.day to RevisionKind.NEW,
            row.day to RevisionKind.CONFLICT, moved.day to RevisionKind.CONFLICT,
        )
        history.changes.map { it.detected }.toSet() shouldBe setOf(shifted.completedAt)
    }

    @Test
    fun `shift stays unresolved when one alternative is no longer covered`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val shifted = check(1, moved)
        val rolled = check(2, moved).copy(window = EventWindow(moved.day, window.through))
        val history = EventHistory.of(listOf(first, shifted, rolled), rolled.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(moved.day)
        history.reference.toSet() shouldBe setOf(row, moved)
        history.changes.map { it.detected }.toSet() shouldBe setOf(shifted.completedAt)
    }

    @Test
    fun `restoration requires the original terms and absence of competing dates`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val shifted = check(1, moved)
        val changedOriginal = row.copy(amount = Money.of("99", CurrencyCode.RUB))
        val altered = check(2, changedOriginal)
        val both = check(3, row, moved)
        val originalOnly = check(4, row.copy(createdAt = t.plusSeconds(2)))
        val checks = listOf(first, shifted, altered, both, originalOnly)

        val alteredHistory = EventHistory.of(checks, altered.completedAt)
        alteredHistory.active shouldBe emptyList<CorporateRow>()
        alteredHistory.reference.toSet() shouldBe setOf(row, changedOriginal, moved)
        EventHistory.of(checks, both.completedAt).active shouldBe emptyList<CorporateRow>()
        val restored = EventHistory.of(checks, originalOnly.completedAt)
        restored.active shouldBe originalOnly.rows
        restored.ambiguous shouldBe emptySet<LocalDate>()
        restored.changes.any { it.kind == RevisionKind.CONFLICT && it.detected == shifted.completedAt } shouldBe true
    }

    @Test
    fun `restoration cannot rely on an uncovered competing date`() {
        val moved = row.copy(at = window.through.atStartOfDay(java.time.ZoneOffset.UTC).toInstant())
        val shifted = check(1, moved)
        val partialReturn = check(2, row).copy(window = EventWindow(window.from, moved.day.minusDays(1)))
        val verifiedReturn = check(3, row)
        val checks = listOf(first, shifted, partialReturn, verifiedReturn)

        val partial = EventHistory.of(checks, partialReturn.completedAt)
        partial.active shouldBe emptyList<CorporateRow>()
        partial.ambiguous shouldBe setOf(row.day)
        EventHistory.of(checks, verifiedReturn.completedAt).active shouldBe listOf(row)
    }

    @Test
    fun `ambiguous terms do not return to active after an empty fetch and a repeated alternative`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val last = check(3, moved)
        val history = EventHistory.of(listOf(first, check(1, moved), check(2), last), last.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, moved.day)
    }

    @Test
    fun `explicit cancellation of original date resolves single shifted alternative`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val cancelled = row.copy(type = "Cancelled", amount = null)
        val last = check(2, moved, cancelled)
        val history = EventHistory.of(listOf(first, check(1, moved), last), last.completedAt)

        history.active shouldBe listOf(moved)
        history.ambiguous shouldBe emptySet<LocalDate>()
        history.reference.toSet() shouldBe setOf(cancelled, moved)
        history.changes.last() shouldBe Revision(row.day, last.completedAt, RevisionKind.CANCELLED, row, cancelled)
    }

    @Test
    fun `cancelling one date does not resolve remaining linked alternatives`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val movedAgain = row.copy(at = t.plusSeconds(172800))
        val last = check(3, moved.copy(type = "Cancelled"), movedAgain)
        val checks = listOf(first, check(1, moved), check(2, movedAgain), last)
        val history = EventHistory.of(checks, last.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, movedAgain.day)
    }

    @Test
    fun `overlapping shifts retain original terms from both groups when they join`() {
        val other = row.copy(at = t.plusSeconds(172800))
        val moved = row.copy(at = t.plusSeconds(86400))
        val movedOther = other.copy(at = t.plusSeconds(259200))
        val joined = row.copy(at = t.plusSeconds(345600))
        val last = check(3, joined)
        val restored = check(4, row, other)
        val checks = listOf(check(0, row, other), check(1, moved, other), check(2, moved, movedOther), last, restored)

        val history = EventHistory.of(checks, last.completedAt)
        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, moved.day, other.day, movedOther.day, joined.day)
        EventHistory.of(checks, restored.completedAt).active.toSet() shouldBe setOf(row, other)
    }

    @Test
    fun `UTC and Moscow date disagreements retain each original calendar timestamp`() {
        val crossed = Instant.parse("2026-12-13T21:00:00Z")
        val conflicted = row.copy(at = crossed, lastBuy = crossed, payment = crossed, declared = crossed)
        val history = EventHistory.of(listOf(check(0, conflicted)), t)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day)
        history.reference shouldBe listOf(conflicted)
        history.diagnostics.toSet() shouldBe setOf(
            EventDiagnostic(conflicted, EventDateField.RECORD, crossed, t),
            EventDiagnostic(conflicted, EventDateField.LAST_BUY, crossed, t),
            EventDiagnostic(conflicted, EventDateField.PAYMENT, crossed, t),
            EventDiagnostic(conflicted, EventDateField.DECLARED, crossed, t),
        )
        history.changes shouldBe emptyList<Revision>()
    }

    @Test
    fun `report timestamp correction restores eligibility without deleting its diagnostic`() {
        val crossed = Instant.parse("2026-12-13T21:00:00Z")
        val report = ReportRow(crossed, 2026, 4, "QUARTER")
        val corrected = report.copy(at = t)
        val reports = first.copy(key = key.copy(kind = CorporateKind.REPORT), rows = listOf(report))
        val fixed = reports.copy(attemptedAt = t.plusSeconds(1), completedAt = t.plusSeconds(1), rows = listOf(corrected))
        val history = EventHistory.of(listOf(reports, fixed), fixed.completedAt)

        history.active shouldBe listOf(corrected)
        history.ambiguous shouldBe emptySet<LocalDate>()
        history.diagnostics shouldBe listOf(EventDiagnostic(report, EventDateField.REPORT, crossed, t))
        history.changes shouldBe listOf(Revision(report.day, fixed.completedAt, RevisionKind.CHANGED, report, corrected))
    }

    @ParameterizedTest
    @EnumSource(value = EventDateField::class, names = ["LAST_BUY", "PAYMENT", "DECLARED"])
    fun `disputed optional date masks only that field in active terms`(field: EventDateField) {
        val crossed = Instant.parse("2026-12-13T21:00:00Z")
        val certain = row.copy(lastBuy = t.minusSeconds(86400), declared = t.minusSeconds(172800))
        val (observed, eligible) = when (field) {
            EventDateField.LAST_BUY -> certain.copy(lastBuy = crossed) to certain.copy(lastBuy = null)
            EventDateField.PAYMENT -> certain.copy(payment = crossed) to certain.copy(payment = null)
            EventDateField.DECLARED -> certain.copy(declared = crossed) to certain.copy(declared = null)
            else -> error("Expected an optional field")
        }
        val known = check(0, certain)
        val updated = check(1, observed)
        val history = EventHistory.of(listOf(known, updated), updated.completedAt)

        history.active shouldBe listOf(eligible)
        history.ambiguous shouldBe emptySet<LocalDate>()
        history.reference shouldBe listOf(observed)
        history.success?.rows shouldBe listOf(observed)
        history.diagnostics shouldBe listOf(EventDiagnostic(observed, field, crossed, updated.completedAt))
        history.changes shouldBe listOf(Revision(observed.day, updated.completedAt, RevisionKind.CHANGED, certain, observed))
    }

    @Test
    fun `optional missing dates remain absent without making the observation ambiguous`() {
        val noDates = row.copy(payment = null, createdAt = Instant.parse("2026-12-13T21:00:00Z"))
        val history = EventHistory.of(listOf(check(0, noDates)), t)

        history.active shouldBe listOf(noDates)
        history.ambiguous shouldBe emptySet<LocalDate>()
        history.diagnostics shouldBe emptyList<EventDiagnostic>()
    }

    @Test
    fun `cancellation with a disputed record date cannot cancel original terms`() {
        val cancelled = row.copy(at = Instant.parse("2026-12-13T21:00:00Z"), type = "Cancelled")
        val marker = check(1, cancelled)
        val history = EventHistory.of(listOf(first, marker), marker.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day)
        history.changes.single().kind shouldBe RevisionKind.CONFLICT
    }

    @Test
    fun `disappeared conflicting terms remain flagged in reference until unambiguous replacement`() {
        val other = row.copy(amount = Money.of("12", CurrencyCode.RUB))
        val empty = check(2)
        val returned = check(3, other)
        val checks = listOf(first, check(1, row, other), empty, returned)
        val history = EventHistory.of(checks, empty.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day)
        history.reference.toSet() shouldBe setOf(row, other)
        EventHistory.of(checks, returned.completedAt).active shouldBe listOf(other)
    }

    @Test
    fun `ambiguous UTC record date also blocks the competing Moscow date`() {
        val crossed = row.copy(at = Instant.parse("2026-12-13T21:00:00Z"))
        val other = row.copy(at = t.plusSeconds(86400))
        val history = EventHistory.of(listOf(check(0, crossed, other)), t)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, other.day)
        history.reference.toSet() shouldBe setOf(crossed, other)
    }

    @Test
    fun `an explicitly cancelled successor reappearing does not release competing terms`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val later = row.copy(at = t.plusSeconds(172800))
        val cancellation = moved.copy(type = "Cancelled")
        val last = check(5, moved, later)
        val checks = listOf(first, check(1, moved), check(2, later), check(3, cancellation, later),
            check(4, later), last)
        val history = EventHistory.of(checks, last.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, moved.day, later.day)
    }

    @Test
    fun `partial return cannot resolve a shift with competing original terms`() {
        val competing = row.copy(amount = Money.of("12", CurrencyCode.RUB))
        val other = row.copy(at = t.plusSeconds(86400))
        val moved = row.copy(at = t.plusSeconds(172800))
        val partialReturn = check(2, other)
        val checks = listOf(check(0, row, competing, other), check(1, moved), partialReturn)
        val history = EventHistory.of(checks, partialReturn.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, other.day, moved.day)
    }

    @Test
    fun `shift into conflicting terms does not report duplicate revisions`() {
        val moved = row.copy(at = t.plusSeconds(86400))
        val changed = moved.copy(amount = Money.of("12", CurrencyCode.RUB))
        val last = check(1, moved, changed)
        val history = EventHistory.of(listOf(first, last), last.completedAt)

        history.changes.count { it.day == moved.day && it.kind == RevisionKind.CONFLICT } shouldBe 1
        history.ambiguous shouldBe setOf(row.day, moved.day)
    }

    @Test
    fun `multiple cancellation markers are not proof that a disappeared date is cancelled`() {
        val cancelled = row.copy(type = "Cancelled", amount = null)
        val conflicting = cancelled.copy(payment = null)
        val moved = row.copy(at = t.plusSeconds(86400))
        val last = check(1, moved)
        val history = EventHistory.of(listOf(check(0, cancelled, conflicting), last), last.completedAt)

        history.active shouldBe emptyList<CorporateRow>()
        history.ambiguous shouldBe setOf(row.day, moved.day)
    }

    private fun check(seconds: Long, vararg rows: CorporateRow) =
        first.copy(attemptedAt = t.plusSeconds(seconds), completedAt = t.plusSeconds(seconds), rows = rows.toList())

    private fun CorporateRow.copyWithoutCreation() = (this as DividendRow).copy(createdAt = null)
}
