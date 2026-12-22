package ru.enzolu.invest.digest.corporate

import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.analytics.corporate.Match
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.digest.collect.InMemoryBondSchedules
import ru.enzolu.invest.digest.collect.InMemoryInstruments
import ru.enzolu.invest.digest.collect.InMemoryOperations
import ru.enzolu.invest.digest.collect.InMemorySnapshots
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.digest.collect.rub
import ru.enzolu.invest.digest.collect.sberInstrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.CorporateRow
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

class CorporateCalendarTest {
    private val asOf = Instant.parse("2026-12-13T16:10:00Z")
    private val d = asOf.moscowDate()
    private val a = InstrumentUid("share-a")
    private val b = InstrumentUid("share-b")
    private val first = stored(1)
    private val second = stored(2)
    private val snapshots = InMemorySnapshots()
    private val operations = InMemoryOperations()
    private val instruments = InMemoryInstruments()
    private val checks = Checks()
    private val bonds = InMemoryBondSchedules()
    private val calendar = CorporateCalendar(CorporateUniverse(snapshots, operations, instruments), checks, bonds)

    @Test
    fun `today and day 30 are included in sorted timeline, day 31 is not`() {
        val bond = bond("fresh")
        val expired = bond("expired")
        val future = bond("future")
        share(a)
        snapshot(1, asOf, listOf(a, bond, expired, future))
        check(div(a), terms(d.plusDays(1), d, d.plusDays(14)))
        check(report(a), reportOn(d.plusDays(14)), reportOn(d.plusDays(30)), reportOn(d.plusDays(31)))
        schedule(bond, asOf)
        schedule(expired, asOf.minusSeconds(7 * 86400L))
        schedule(future, asOf.plusSeconds(1))

        val result = calendar.read(listOf(first), asOf).accounts.single()

        result.timeline.map { Triple(it.date, it.role, it.uid) } shouldBe listOf(
            Triple(d, DateRole.LAST_BUY, a), Triple(d, DateRole.COUPON, bond),
            Triple(d.plusDays(1), DateRole.RECORD, a),
            Triple(d.plusDays(14), DateRole.PAYMENT, a), Triple(d.plusDays(14), DateRole.REPORT, a),
            Triple(d.plusDays(30), DateRole.REPORT, a), Triple(d.plusDays(30), DateRole.OFFER, bond),
        )
        val payment = result.timeline.single { it.role == DateRole.PAYMENT }
        result.timeline.filter { it.amount != null }.map { it.role to it.amount } shouldBe listOf(DateRole.PAYMENT to rub("20"))
        payment.estimate?.basis shouldBe EstimateBasis.RETAIN
        payment.estimate?.observedAt shouldBe asOf
        payment.estimate?.pieces shouldBe BigDecimal("2")
        result.dividends.single().estimate.amount shouldBe rub("20")
    }

    @Test
    fun `calendar limits schedules to explicitly supported shares without hiding booked income`() {
        val preferred = InstrumentUid("preferred")
        val legacy = InstrumentUid("legacy")
        val adr = InstrumentUid("adr")
        val gdr = InstrumentUid("gdr")
        val reit = InstrumentUid("reit")
        val held = listOf(a, preferred, legacy, adr, gdr, reit)
        share(a)
        share(preferred, ShareType.PREFERRED)
        share(legacy, null)
        share(adr, ShareType.ADR)
        share(gdr, ShareType.GDR)
        share(reit, ShareType.REIT)
        snapshot(1, asOf, held)
        val row = terms(d.plusDays(2), d.plusDays(1), d.plusDays(10))
        for (uid in held) {
            check(div(uid), row)
            check(report(uid), reportOn(d.plusDays(1)))
        }
        credit(1, gdr, asOf)

        val result = calendar.read(listOf(first), asOf).accounts.single()

        result.histories.keys shouldBe setOf(div(a), report(a), div(preferred), report(preferred))
        result.timeline.map { it.uid }.toSet() shouldBe setOf(a, preferred)
        result.dividends.associate { it.uid to it.estimate.amount } shouldBe mapOf(a to rub("20"), preferred to rub("20"))
        result.warnings shouldBe listOf(
            "Акции вне календаря (инструменты вне охвата): 4. Охват: обычные и привилегированные акции TQBR в RUB.",
        )
        result.booked.map { it.instrumentUid to it.amount } shouldBe listOf(gdr to rub("20"))
        calendar.readIncome(listOf(first), asOf).accounts.single().booked shouldBe result.booked
    }

    @Test
    fun `reports keep distinct periods even when an instrument has one shared publication day`() {
        share(a)
        snapshot(1, asOf, a)
        val firstPeriod = ReportRow(d.utc(), 2026, 1, "Quarter")
        val secondPeriod = firstPeriod.copy(number = 2)
        check(report(a), firstPeriod, secondPeriod)

        val rows = calendar.read(listOf(first), asOf).accounts.single().timeline

        rows.map { it.role to it.reportPeriod } shouldBe listOf(
            DateRole.REPORT to ReportPeriod(2026, 1, "Quarter"),
            DateRole.REPORT to ReportPeriod(2026, 2, "Quarter"),
        )
    }

    @Test
    fun `current unsynced operations cannot hide a conditional estimate before its credit window`() {
        share(a)
        snapshot(1, asOf, a)
        snapshots.save(snapshots.findLatest(1)!!.copy(operationsSynced = false))
        check(div(a), terms(d.plusDays(2), d.plusDays(1), d.plusDays(10)))

        val result = calendar.read(listOf(first), asOf).accounts.single()

        result.dividends.map { it.estimate.amount } shouldBe listOf(rub("20"))
        result.timeline.filter { it.role == DateRole.PAYMENT }.map { it.amount } shouldBe listOf(rub("20"))
    }

    @Test
    fun `uses active masked dates even when raw display terms retain disputed timestamps`() {
        share(a)
        snapshot(1, asOf, a)
        val row = terms(d.plusDays(1), d, d.plusDays(5)).copy(payment = d.plusDays(5).utc().plusSeconds(22 * 3600L))
        check(div(a), row)

        val view = calendar.read(listOf(first), asOf).accounts.single()

        view.timeline.map { it.role } shouldBe listOf(DateRole.LAST_BUY, DateRole.RECORD)
        view.dividends.single().row.payment shouldBe row.payment
        view.dividends.single().estimate.amount shouldBe null
        view.dividends.single().match shouldBe Match.UNRESOLVED
    }

    @Test
    fun `does not associate a credit when an undated competitor overlaps its window`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, asOf, a)
        credit(1, a, asOf.minusSeconds(3600))
        val eligible = terms(d.minusDays(6), d.minusDays(7), d)
        // No last-buy or payment date, so no possible estimate, but it can still compete for the credit.
        val uncertain = DividendRow(d.minusDays(5).utc(), null)
        check(div(a), eligible, uncertain)

        val result = calendar.read(listOf(first), asOf).accounts.single()

        result.dividends.map { it.match } shouldBe listOf(Match.UNRESOLVED, Match.UNRESOLVED)
        result.timeline.single { it.role == DateRole.PAYMENT }.amount shouldBe null
        result.booked.single().amount shouldBe rub("20")
    }

    @Test
    fun `a disputed cancellation can compete until its record date is unambiguous`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, asOf, a)
        credit(1, a, asOf.minusSeconds(3600))
        val eligible = terms(d.minusDays(6), d.minusDays(7), d)
        val cancelled = DividendRow(d.minusDays(5).utc(), null, type = "Cancelled")
        val disputed = cancelled.copy(at = cancelled.at.plusSeconds(22 * 3600L))
        check(div(a), eligible, disputed, checkedAt = asOf.minusSeconds(1))

        val ambiguous = calendar.read(listOf(first), asOf).accounts.single()

        ambiguous.dividends.map { it.match } shouldBe listOf(Match.UNRESOLVED, Match.UNRESOLVED)
        ambiguous.timeline.single().amount shouldBe null
        check(div(a), eligible, cancelled)

        val resolved = calendar.read(listOf(first), asOf).accounts.single()

        resolved.dividends.map { it.match } shouldBe listOf(Match.LIKELY, Match.NO_LINK)
    }

    @Test
    fun `a partial check blocks matching only when missing record dates could precede the credit`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, asOf, a)
        credit(1, a, asOf.minusSeconds(3600))
        val eligible = terms(d.minusDays(6), d.minusDays(7), d)
        val key = div(a)
        // A record before this lower bound could still account for today's credit.
        check(key, eligible, checkedAt = asOf.minusSeconds(1), window = EventWindow(d.minusDays(20), d.plusDays(90)))

        val earlierGap = calendar.read(listOf(first), asOf).accounts.single()

        earlierGap.coverage[key] shouldBe CorporateCoverage.PARTIAL
        earlierGap.dividends.single().match shouldBe Match.UNRESOLVED
        earlierGap.timeline.single().amount shouldBe null
        // The remaining gap is all after the credit, so a record there cannot compete.
        check(key, eligible, window = EventWindow(d.minusDays(90), d))

        val futureGap = calendar.read(listOf(first), asOf).accounts.single()

        futureGap.coverage[key] shouldBe CorporateCoverage.PARTIAL
        futureGap.dividends.single().match shouldBe Match.LIKELY
        futureGap.timeline.single().amount shouldBe null
    }

    @Test
    fun `an aged out undated reference does not indefinitely block a fresh exact match`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, asOf, a)
        credit(1, a, asOf.minusSeconds(3600))
        val active = terms(d.minusDays(6), d.minusDays(7), d)
        val expired = DividendRow(d.minusDays(91).utc(), null)
        check(div(a), active, expired, checkedAt = past(1), window = EventWindow(d.minusDays(91), d.plusDays(89)))
        check(div(a), active)

        val result = calendar.read(listOf(first), asOf).accounts.single()

        result.dividends.map { it.match } shouldBe listOf(Match.LIKELY)
        result.timeline.single().amount shouldBe null
    }

    @Test
    fun `an exact credit is likely only with fresh snapshot and never adds projected cash`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, past(1), a)
        credit(1, a, past(2))
        check(div(a), terms(d.minusDays(6), d.minusDays(7), d))

        val stale = calendar.read(listOf(first), asOf).accounts.single()
        stale.dividends.map { it.match } shouldBe listOf(Match.UNRESOLVED)
        stale.timeline.single().amount shouldBe null
        snapshot(1, asOf, a)

        val fresh = calendar.read(listOf(first), asOf).accounts.single()
        fresh.dividends.single().match shouldBe Match.LIKELY
        fresh.dividends.single().estimate.amount shouldBe null
        fresh.timeline.single().amount shouldBe null
        fresh.booked.single().amount shouldBe rub("20")
    }

    @Test
    fun `sold-only dividend uses historical pieces and does not show a later distribution or report`() {
        share(a)
        share(b)
        snapshot(1, past(8), a)
        snapshot(1, asOf, b)
        snapshot(2, asOf, a)
        val heldThenSold = terms(d.minusDays(7), d.minusDays(8), d.plusDays(1))
        val later = terms(d.plusDays(8), d.plusDays(7), d.plusDays(9))
        check(div(a), heldThenSold, later)
        check(report(a), reportOn(d))
        check(report(b), reportOn(d))

        val (sold, holder) = calendar.read(listOf(second, first), asOf).accounts

        sold.dividends.map { it.row to it.estimate.amount } shouldBe listOf(heldThenSold to rub("20"))
        val payment = sold.timeline.single { it.role == DateRole.PAYMENT }
        payment.estimate?.basis shouldBe EstimateBasis.HISTORICAL
        payment.estimate?.observedAt shouldBe past(8)
        sold.timeline.filter { it.role == DateRole.REPORT }.map { it.uid } shouldBe listOf(b)
        sold.histories.keys shouldBe setOf(div(a), div(b), report(b))
        holder.timeline.filter { it.role == DateRole.REPORT }.map { it.uid } shouldBe listOf(a)
        holder.histories.keys shouldBe setOf(div(a), report(a))
    }

    @Test
    fun `a same UID credit makes otherwise untracked historical terms visible only for its account`() {
        share(a)
        share(b)
        snapshot(1, asOf)
        snapshot(2, asOf)
        val row = terms(d.minusDays(60), d.minusDays(61), d.minusDays(40))
        credit(1, a, past(38))
        credit(2, b, past(38))
        check(div(a), row)

        val (recipient, other) = calendar.read(listOf(first, second), asOf).accounts

        recipient.dividends.map { it.row } shouldBe listOf(row)
        recipient.dividends.map { it.match } shouldBe listOf(Match.UNRESOLVED)
        recipient.coverage shouldBe mapOf(div(a) to CorporateCoverage.FRESH)
        recipient.histories.getValue(div(a)).latest?.completedAt shouldBe asOf
        other.histories shouldBe emptyMap()
        other.coverage shouldBe emptyMap()
        other.dividends shouldBe emptyList()
        other.booked.map { it.instrumentUid } shouldBe listOf(b)
    }

    @Test
    fun `credit only rows distinguish stale and failed checks without claiming coverage of other dates`() {
        share(a)
        snapshot(1, asOf)
        val record = d.minusDays(60)
        val row = terms(record, record.minusDays(1), d.minusDays(40))
        credit(1, a, past(38))
        val key = div(a)
        val checkedAt = asOf.minusSeconds(36 * 3600L)
        check(key, row, checkedAt = checkedAt, window = EventWindow(record, record))

        val stale = calendar.read(listOf(first), asOf).accounts.single()

        stale.coverage shouldBe mapOf(key to CorporateCoverage.STALE)
        stale.histories.getValue(key).latest?.completedAt shouldBe checkedAt
        check(key, failure = CorporateFailure.UNAVAILABLE)

        val failed = calendar.read(listOf(first), asOf).accounts.single()

        failed.coverage shouldBe mapOf(key to CorporateCoverage.FAILED)
        failed.histories.getValue(key).latest?.completedAt shouldBe asOf
        failed.histories.getValue(key).success?.completedAt shouldBe checkedAt
        failed.dividends.single().estimate.amount shouldBe null
    }

    @Test
    fun `a disappeared old pending dividend stays in revision history only for its prior owner`() {
        share(a)
        snapshot(1, past(121), a)
        snapshot(1, asOf)
        snapshot(2, asOf, a)
        val record = d.minusDays(120)
        val window = EventWindow(record, d.plusDays(90))
        val row = terms(record, record.minusDays(1), d.plusDays(1))
        check(div(a), row, checkedAt = past(14), window = window)
        check(div(a), checkedAt = past(13), window = window)
        // The newest successful batch does not return pending UID a.

        val (sold, holder) = calendar.read(listOf(first, second), asOf).accounts

        sold.dividends.map { it.row } shouldBe listOf(row)
        sold.dividends.single().estimate.amount shouldBe null
        sold.revisions.map { it.revision.kind } shouldBe listOf(RevisionKind.MISSING)
        sold.timeline shouldBe emptyList()
        holder.dividends shouldBe emptyList()
        holder.revisions shouldBe emptyList()
        calendar.read(listOf(first, second), asOf.plusSeconds(86400)).accounts.first().revisions shouldBe emptyList()
    }

    @Test
    fun `an explicit cancelled row without last buy retains prior sold scope without creating cash`() {
        share(a)
        snapshot(1, past(8), a)
        snapshot(1, asOf)
        snapshot(2, asOf)
        val original = terms(d.minusDays(7), d.minusDays(8), d.plusDays(1))
        val cancelled = DividendRow(original.at, null, type = "Cancelled")
        check(div(a), original, checkedAt = past(1))
        check(div(a), cancelled)

        val (sold, unrelated) = calendar.read(listOf(first, second), asOf).accounts

        sold.dividends.map { it.row } shouldBe listOf(cancelled)
        sold.dividends.single().match shouldBe Match.NO_LINK
        sold.revisions.map { it.revision.kind } shouldBe listOf(RevisionKind.CANCELLED)
        sold.timeline shouldBe emptyList()
        unrelated.histories shouldBe emptyMap()
        unrelated.dividends shouldBe emptyList()
    }

    @Test
    fun `keeps a recent removal after the payment tail ends without exposing it to an unrelated account`() {
        share(a)
        snapshot(1, past(121), a)
        snapshot(1, asOf)
        snapshot(2, asOf, a)
        val record = d.minusDays(120)
        val window = EventWindow(record, d.plusDays(90))
        val row = terms(record, record.minusDays(1), d.minusDays(40))
        check(div(a), row, checkedAt = past(14), window = window)
        check(div(a), checkedAt = past(13), window = window)

        val (sold, holder) = calendar.read(listOf(first, second), asOf).accounts

        sold.revisions.map { it.revision.kind } shouldBe listOf(RevisionKind.MISSING)
        sold.dividends.map { it.row } shouldBe listOf(row)
        holder.revisions shouldBe emptyList()
        holder.dividends shouldBe emptyList()
    }

    @ParameterizedTest
    @EnumSource(names = ["CHANGED", "CANCELLED"])
    fun `keeps a scoped revision for fourteen days when a paid record rolls out of the window`(kind: RevisionKind) {
        share(a)
        val detectedAt = past(1)
        val record = detectedAt.moscowDate().minusDays(90)
        val lastBuy = record.minusDays(1)
        val original = terms(record, lastBuy, detectedAt.moscowDate().minusDays(31))
        val revised = when (kind) {
            RevisionKind.CHANGED -> original.copy(amount = rub("11"))
            RevisionKind.CANCELLED -> DividendRow(original.at, null, type = "Cancelled")
            else -> error("unexpected revision kind")
        }
        snapshot(1, past(92), a)
        snapshot(1, past(2))
        snapshot(1, asOf)
        snapshot(2, asOf, a)
        val window = EventWindow.of(detectedAt.moscowDate(), CorporateKind.DIVIDEND)
        check(div(a), original, checkedAt = past(2), window = EventWindow.of(past(2).moscowDate(), CorporateKind.DIVIDEND))
        check(div(a), revised, checkedAt = detectedAt, window = window)

        calendar.read(listOf(first), detectedAt).accounts.single().revisions.single().revision.kind shouldBe kind

        val (sold, holder) = calendar.read(listOf(first, second), asOf).accounts

        sold.revisions.map { it.revision.kind } shouldBe listOf(kind)
        sold.revisions.single().revision.previous shouldBe original
        sold.revisions.single().revision.current shouldBe revised
        sold.timeline shouldBe emptyList()
        sold.dividends.map { it.row to it.estimate.amount } shouldBe
            if (kind == RevisionKind.CHANGED) emptyList() else listOf(revised to null)
        holder.revisions shouldBe emptyList()
        holder.dividends shouldBe emptyList()
        check(div(a)) // The current window no longer covers the previous terms.

        val current = calendar.read(listOf(first), asOf)
        current.accounts.single().coverage shouldBe emptyMap()
        current.accounts.single().histories.keys shouldBe setOf(div(a))
        current.accounts.single().revisions.map { it.revision.kind } shouldBe listOf(kind)

        val lastDay = detectedAt.plusSeconds(13 * 86400L)
        val dayAfter = detectedAt.plusSeconds(14 * 86400L)
        calendar.read(listOf(first), lastDay).accounts.single().revisions.single().revision.kind shouldBe kind
        val expired = calendar.read(listOf(first), dayAfter).accounts.single()
        expired.revisions shouldBe emptyList()
        expired.dividends shouldBe emptyList()
    }

    @ParameterizedTest
    @EnumSource(names = ["CHANGED", "CANCELLED"])
    fun `only the holder at detection keeps the rolled out revision without proof of entitlement`(kind: RevisionKind) {
        share(a)
        val detectedAt = past(1)
        val detectedDay = detectedAt.moscowDate()
        val record = detectedDay.minusDays(90)
        val original = terms(record, record.minusDays(1), detectedDay.minusDays(31))
        val revised = when (kind) {
            RevisionKind.CHANGED -> original.copy(amount = rub("11"))
            RevisionKind.CANCELLED -> DividendRow(original.at, null, type = "Cancelled")
            else -> error("unexpected revision kind")
        }
        val former = stored(3)
        val soldAtDetection = stored(4)
        snapshot(1, detectedAt.minusSeconds(60), a)
        snapshot(1, asOf, a)
        snapshot(2, past(2))
        snapshot(2, detectedAt.plusSeconds(60), a)
        snapshot(2, asOf, a)
        snapshot(3, past(2), a)
        snapshot(3, detectedAt.minusSeconds(60))
        snapshot(4, detectedAt.minusSeconds(60), a)
        snapshot(4, asOf)
        check(div(a), original, checkedAt = past(2), window = EventWindow.of(detectedDay.minusDays(1), CorporateKind.DIVIDEND))
        check(div(a), revised, checkedAt = detectedAt, window = EventWindow.of(detectedDay, CorporateKind.DIVIDEND))
        check(div(a)) // No current row can revive the old terms after the record rolls out.

        for (day in listOf(0L, 1L, 13L)) withClue("D+$day") {
            val view = calendar.read(listOf(first, second, former, soldAtDetection), detectedAt.plusSeconds(day * 86400))
            val (holder, lateBuyer, soldBeforeDetection, soldAfterDetection) = view.accounts

            lateBuyer.revisions shouldBe emptyList()
            soldBeforeDetection.revisions shouldBe emptyList()
            holder.revisions.map { it.revision.kind to it.revision.detected } shouldBe listOf(kind to detectedAt)
            soldAfterDetection.revisions shouldBe holder.revisions
            holder.dividends.all { it.estimate.amount == null } shouldBe true
            holder.timeline shouldBe emptyList()
            if (day > 0) {
                holder.dividends.map { it.row } shouldBe if (kind == RevisionKind.CHANGED) emptyList() else listOf(revised)
            }
        }
        val expired = calendar.read(listOf(first), detectedAt.plusSeconds(14 * 86400L)).accounts.single()
        expired.revisions shouldBe emptyList()
        expired.dividends shouldBe emptyList()
    }

    @Test
    fun `a relevant revision does not display the amended future distribution to a sold owner`() {
        share(a)
        snapshot(1, past(8), a)
        snapshot(1, asOf)
        val original = terms(d.plusDays(2), d.minusDays(8), d.plusDays(3))
        val amended = original.copy(lastBuy = d.plusDays(1).utc(), amount = rub("11"))
        check(div(a), original, checkedAt = past(1))
        check(div(a), amended)

        val sold = calendar.read(listOf(first), asOf).accounts.single()

        sold.revisions.map { it.revision.kind } shouldBe listOf(RevisionKind.CHANGED)
        sold.revisions.single().revision.current shouldBe null
        sold.dividends.map { it.row } shouldBe emptyList()
        sold.timeline shouldBe emptyList()
    }

    @Test
    fun `failed lookup of older sold history does not suppress already loaded reports`() {
        share(a)
        share(b)
        snapshot(1, past(121), a)
        snapshot(1, asOf, b)
        check(report(b), reportOn(d))
        checks.failOn = div(a)

        val view = calendar.read(listOf(first), asOf).accounts.single()

        view.timeline.map { it.uid } shouldBe listOf(b)
        view.coverage[report(b)] shouldBe CorporateCoverage.FRESH
        view.histories.keys shouldBe setOf(div(b), report(b))
        view.warnings.any { it.contains("изменения", ignoreCase = true) } shouldBe true
    }

    @Test
    fun `unresolved shift remains partial and dated in commands after a successful empty check`() {
        share(a)
        snapshot(1, asOf, a)
        val firstDay = d.plusDays(2)
        val initial = terms(firstDay, d.plusDays(1), d.plusDays(5))
        val moved = initial.copy(at = d.plusDays(3).utc())
        check(div(a), initial, checkedAt = asOf.minusSeconds(120))
        check(div(a), moved, checkedAt = asOf.minusSeconds(60))
        check(div(a))
        check(report(a))

        val view = calendar.read(listOf(first), asOf)
        val text = ru.enzolu.invest.digest.render.CorporateRenderer().render(CalendarPage.DIVIDENDS, view)

        text.contains("дивиденды: противоречивые или неоднозначные данные · проверка 13.12.2026 19:10 МСК") shouldBe true
        text.contains("дивиденды: в проверенном расписании за этот период нет записей") shouldBe false
        view.accounts.single().timeline shouldBe emptyList()
    }

    @Test
    fun `failed or stale dividend check is reference only while another kind and booked cash still work`() {
        share(a)
        share(b)
        snapshot(1, asOf, listOf(a, b))
        credit(1, a, asOf)
        val row = terms(d.plusDays(1), d, d.plusDays(2))
        check(div(a), row, checkedAt = past(1))
        check(div(a), failure = CorporateFailure.UNAVAILABLE)
        check(div(b), row, checkedAt = asOf.minusSeconds(36 * 3600L))
        check(report(a), reportOn(d))
        check(report(b))

        val result = calendar.read(listOf(first), asOf).accounts.single()

        result.coverage shouldBe mapOf(div(a) to CorporateCoverage.FAILED, div(b) to CorporateCoverage.STALE,
            report(a) to CorporateCoverage.FRESH, report(b) to CorporateCoverage.EMPTY)
        result.timeline.map { it.role to it.uid } shouldBe listOf(DateRole.REPORT to a)
        result.dividends.map { it.estimate.amount } shouldBe listOf(null, null)
        result.booked.single().amount shouldBe rub("20")
    }

    @Test
    fun `repository errors are not empty checks and do not block the income cutoff`() {
        val bond = bond("held")
        snapshot(1, asOf.minusSeconds(60), bond)
        credit(1, null, asOf.minusSeconds(60))
        credit(1, null, asOf.minusSeconds(30))
        val failingBonds = object : BondScheduleRepository by bonds {
            override fun findBySecids(secids: Collection<String>) = error("synthetic bond read failure")
        }
        val service = CorporateCalendar(CorporateUniverse(snapshots, operations, instruments), checks, failingBonds)
        checks.broken = true

        val view = service.read(listOf(first, second), asOf)

        view.accounts.first().booked.map { it.ts } shouldBe listOf(asOf.minusSeconds(60))
        view.accounts.first().warnings.any { it.contains("календарь недоступен", ignoreCase = true) } shouldBe true
        view.accounts.first().bondWarnings.isNotEmpty() shouldBe true
        view.accounts.last().account.snapshotCoverage(asOf) shouldBe CalendarSnapshotCoverage.MISSING
        service.readIncome(listOf(first, second), asOf).accounts.map { it.booked } shouldBe view.accounts.map { it.booked }
        checks.reads shouldBe 1
    }

    @Test
    fun `anchored replay keeps a sold holding visible without broadening refresh or inventing income`() {
        share(a)
        snapshot(1, past(15))
        trade(past(12), OperationType.BUY)
        trade(past(3), OperationType.SELL)
        snapshot(1, asOf)
        snapshot(2, asOf)
        val pastEvent = terms(d.minusDays(6), d.minusDays(7), d.plusDays(2))
        check(div(a), pastEvent, terms(d.plusDays(4), d.plusDays(3), d.plusDays(5)))
        val stored = listOf(first, second)
        val universe = CorporateUniverse(snapshots, operations, instruments)
        val before = universe.select(stored, asOf, checks).windows
        val view = calendar.read(stored, asOf)
        val sold = view.accounts.first()
        sold.dividends.map { it.row } shouldBe listOf(pastEvent)
        sold.timeline.single().amount shouldBe rub("20")
        sold.timeline.single().estimate?.basis shouldBe EstimateBasis.RECONSTRUCTED
        sold.booked.isEmpty() shouldBe true
        view.accounts.last().dividends.isEmpty() shouldBe true
        universe.select(stored, asOf, checks).windows shouldBe before
        val renderer = ru.enzolu.invest.digest.render.CorporateRenderer()
        renderer.render(CalendarPage.CALENDAR, view).contains("по операциям") shouldBe true
        val text = renderer.render(CalendarPage.DIVIDEND_DETAILS, view)
        text.contains("2 × 10,00") shouldBe true
        text.contains("Остаток сверен по снимкам") shouldBe true
        credit(1, a, past(1))
        val paid = calendar.read(stored, asOf)
        paid.accounts.first().dividends.single().match shouldBe Match.LIKELY
        paid.accounts.first().timeline.single().amount shouldBe null
        paid.accounts.first().booked.single().amount shouldBe rub("20")
        renderer.render(CalendarPage.DIVIDEND_DETAILS, paid).contains("Вероятное зачисление: 20,00") shouldBe true
    }

    @Test
    fun `pre-window purchase is only a hypothesis even with exact cash and never enters the timeline`() {
        share(a)
        trade(past(500), OperationType.BUY)
        snapshot(1, asOf, a)
        val row = terms(d.minusDays(6), d.minusDays(7), d.plusDays(1))
        check(div(a), row)
        val stored = listOf(first)
        val initial = calendar.read(stored, asOf).accounts.single()
        initial.dividends.single().estimate.basis shouldBe EstimateBasis.LEDGER_ONLY
        initial.timeline.single().amount shouldBe null
        initial.timeline.single().estimate?.pieces shouldBe null
        credit(1, a, past(1))
        val view = calendar.read(stored, asOf)
        val account = view.accounts.single()
        account.dividends.single().match shouldBe Match.UNRESOLVED
        account.booked shouldBe calendar.readIncome(stored, asOf).accounts.single().booked
        val renderer = ru.enzolu.invest.digest.render.CorporateRenderer()
        val text = renderer.render(CalendarPage.DIVIDEND_DETAILS, view)
        text.contains("Начальный остаток не подтверждён") shouldBe true
        text.contains("Возможное совпадение: 20,00") shouldBe true
        renderer.render(CalendarPage.CALENDAR, view).contains("Начальный остаток") shouldBe false
    }

    @Test
    fun `early booked cash removes only the affected legacy scenario from upcoming payments without linking it`() {
        share(a)
        share(b)
        trade(past(500), OperationType.BUY)
        snapshots.flags = ru.enzolu.invest.domain.port.SnapshotFlags(past(6), past(4))
        snapshot(1, past(8), a)
        snapshots.save(snapshots.findLatest(1)!!.copy(operationsSynced = false))
        snapshot(1, asOf, a)
        check(div(a), terms(d.minusDays(4), d.minusDays(7), d.plusDays(10)))
        credit(1, b, past(1))
        credit(2, a, past(2))
        credit(1, a, past(5))
        val renderer = ru.enzolu.invest.digest.render.CorporateRenderer()
        fun read() = calendar.readDividends(listOf(first), asOf)
        renderer.render(CalendarPage.DIVIDENDS, read()).contains("Справочно по операциям: 20,00 ₽") shouldBe true

        credit(1, a, asOf)
        val view = read()
        val detail = view.accounts.single().dividends.single()
        detail.credit shouldBe null
        detail.match shouldBe Match.UNRESOLVED
        detail.legacyScenario?.pieces shouldBe BigDecimal("2")
        val reply = renderer.render(CalendarPage.DIVIDENDS, view)
        reply.contains("Справочно по операциям: 20,00 ₽") shouldBe false
        reply.contains("23.12 · SBER") shouldBe false
        reply.contains("13.12.2026 · SBER · +20,00 ₽") shouldBe true
        val details = renderer.render(CalendarPage.DIVIDEND_DETAILS, view)
        details.contains("Зачисление по этой бумаге уже есть") shouldBe true
        details.contains("Вероятное зачисление") shouldBe false
        details.contains("Возможное совпадение") shouldBe false
        view.accounts.single().booked shouldBe calendar.readIncome(listOf(first), asOf).accounts.single().booked
    }

    @Test
    fun `an early credit never proves a link or suppresses an unrelated payment`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, asOf, a)
        check(div(a), terms(d.minusDays(4), d.minusDays(7), d.plusDays(10)))
        val cash = Operation("cash", 1, null, past(1), OperationType.DIVIDEND, "OPERATION_TYPE_DIVIDEND",
            OperationState.EXECUTED, a, null, null, rub("20"))
        val ignored = listOf(cash.copy(amount = rub("-20")), cash.copy(state = OperationState.CANCELED),
            cash.copy(type = OperationType.COUPON), cash.copy(instrumentUid = null), cash.copy(ts = asOf.plusSeconds(1)),
            cash.copy(rawType = "OPERATION_TYPE_DIVIDEND_TRANSFER"),
            cash.copy(amount = ru.enzolu.invest.domain.money.Money.of("20", CurrencyCode.USD)))
        operations.saveAll(ignored.mapIndexed { i, op -> op.copy(brokerOpId = "other-$i") })
        fun read() = calendar.read(listOf(first), asOf).accounts.single().dividends.single()
        read().estimate.amount shouldBe rub("20")
        operations.saveAll(listOf(cash))
        val detail = read()
        detail.match shouldBe Match.UNRESOLVED
        detail.credit shouldBe null
        detail.estimate.amount shouldBe null
    }

    @Test
    fun `pre-window cash does not downgrade a separate strict match inside the payment window`() {
        share(a)
        snapshot(1, past(15), a)
        snapshot(1, asOf, a)
        check(div(a), terms(d.minusDays(14), d.minusDays(15), d.plusDays(2)))
        credit(1, a, past(10))
        credit(1, a, past(1))
        val detail = calendar.readDividends(listOf(first), asOf).accounts.single().dividends.single()
        detail.match shouldBe Match.LIKELY
        detail.credit?.day shouldBe d.minusDays(1)
        detail.estimate.amount shouldBe null
    }

    @Test
    fun `cash on record day before the matching window suppresses a verified estimate but not a later record`() {
        share(a)
        snapshot(1, past(7), a)
        snapshot(1, asOf, a)
        val early = terms(d.minusDays(4), d.minusDays(7), d.plusDays(10))
        val later = terms(d.plusDays(3), d.plusDays(2), d.plusDays(14))
        check(div(a), early, later)
        fun payments() = calendar.read(listOf(first), asOf).accounts.single().timeline.filter { it.role == DateRole.PAYMENT }
        payments().map { it.amount } shouldBe listOf(rub("20"), rub("20"))
        credit(1, a, past(4))
        payments().map { it.amount } shouldBe listOf(null, rub("20"))
        payments().first().estimate?.amount shouldBe null
    }

    @Test
    fun `pre-flag observations corroborate only a separate dividend scenario for missing and intraday dates`() {
        share(a)
        trade(past(500), OperationType.BUY)
        val legacy = past(8).minusSeconds(4 * 3600)
        snapshots.flags = ru.enzolu.invest.domain.port.SnapshotFlags(past(6), past(4))
        snapshot(1, legacy, a)
        val old = snapshots.findLatest(1)!!.copy(operationsSynced = false, cashObserved = false, totalValueObserved = false)
        snapshots.save(old)
        snapshot(1, asOf, a)
        check(div(a), terms(d.minusDays(6), d.minusDays(8), d.plusDays(2)),
            terms(d.minusDays(5), d.minusDays(7), d.plusDays(3)))
        val ordinary = calendar.read(listOf(first), asOf).accounts.single()
        ordinary.dividends.all { it.legacyScenario == null } shouldBe true
        val view = calendar.readDividends(listOf(first), asOf)
        val result = view.accounts.single()
        result.timeline shouldBe ordinary.timeline
        result.dividends.map { it.estimate.basis } shouldBe listOf(EstimateBasis.INCOMPLETE, EstimateBasis.INCOMPLETE)
        result.timeline.map { it.amount } shouldBe listOf(null, null)
        val renderer = ru.enzolu.invest.digest.render.CorporateRenderer()
        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view)
        reply.lines().count { "Справочно по операциям" in it && "2 × 10,00 ₽ = 20,00 ₽" in it } shouldBe 2
        reply.contains("Итого по оценённым") shouldBe false
        renderer.render(CalendarPage.CALENDAR, view).contains("20,00 ₽") shouldBe false
        credit(1, a, past(1))
        calendar.readDividends(listOf(first), asOf).accounts.single().dividends.all { it.match != Match.LIKELY } shouldBe true

        fun noScenario() {
            calendar.readDividends(listOf(first), asOf).accounts.single().dividends.all { it.legacyScenario == null } shouldBe true
        }
        snapshots.flags = ru.enzolu.invest.domain.port.SnapshotFlags()
        noScenario()
        snapshots.flags = ru.enzolu.invest.domain.port.SnapshotFlags(past(6), past(4))
        snapshots.save(old.copy(totalValue = rub("1000")))
        noScenario()
        snapshots.save(old.copy(positions = emptyList(), totalValue = rub("0")))
        noScenario()
        snapshots.save(old)
        trade(past(8), OperationType.SELL)
        trade(past(7), OperationType.BUY)
        noScenario()
    }

    @Test
    fun `earlier operations are loaded once for stored estimates and never by the collector or income`() {
        share(a)
        share(b)
        trade(past(500), OperationType.BUY)
        snapshot(1, asOf, listOf(a, b))
        for (uid in listOf(a, b)) check(div(uid), terms(d.minusDays(6), d.minusDays(7), d.plusDays(2)))
        var reads = 0
        val tracked = object : ru.enzolu.invest.domain.port.OperationRepository by operations {
            override fun findSince(accountId: Long, from: Instant): List<Operation> {
                if (from == Instant.EPOCH) reads++
                return operations.findSince(accountId, from)
            }
        }
        val universe = CorporateUniverse(snapshots, tracked, instruments)
        val reports = CorporateCalendar(universe, checks, bonds)
        universe.select(listOf(first), asOf, checks)
        reports.readIncome(listOf(first), asOf)
        reads shouldBe 0
        reports.read(listOf(first), asOf)
        reads shouldBe 1
    }

    private fun trade(at: Instant, side: OperationType) = operations.saveAll(listOf(Operation(
        "$at", 1, null, at, side, side.name, OperationState.EXECUTED, a, BigDecimal("2"), null,
        rub(if (side == OperationType.BUY) "-2" else "2"),
    )))

    private fun stored(id: Long) = StoredAccount(Account(id, "broker-$id", AccountKind.REAL, "Счёт $id", true), null)
    private fun div(uid: InstrumentUid) = CorporateKey(uid, CorporateKind.DIVIDEND)
    private fun report(uid: InstrumentUid) = CorporateKey(uid, CorporateKind.REPORT)
    private fun past(days: Long) = asOf.minusSeconds(days * 86400)
    private fun LocalDate.utc() = atStartOfDay(UTC).toInstant()

    private fun share(uid: InstrumentUid, shareType: ShareType? = ShareType.COMMON) =
        instruments.upsert(sberInstrument(asOf).copy(uid = uid, shareType = shareType))

    private fun bond(name: String): InstrumentUid = InstrumentUid(name).also { uid ->
        instruments.upsert(sberInstrument(asOf).copy(uid = uid, name = name, ticker = name, classCode = "TQCB",
            type = InstrumentType.BOND, nominal = rub("1000")))
    }

    private fun schedule(uid: InstrumentUid, fetchedAt: Instant) = bonds.upsert(BondSchedule(uid.value, CurrencyCode.RUB,
        listOf(Coupon(d, null, null, null, null), Coupon(d.plusDays(31), null, null, BigDecimal.TEN, null)),
        emptyList(), listOf(Offer(d.plusDays(30), null, null)), fetchedAt))

    private fun snapshot(id: Long, at: Instant, uid: InstrumentUid) = snapshot(id, at, listOf(uid))

    private fun snapshot(id: Long, at: Instant, held: List<InstrumentUid> = emptyList()) = snapshots.save(PortfolioSnapshot(
        id, at.moscowDate(), at, rub((held.size * 2).toString()), rub("0"),
        held.map { Position(it, BigDecimal("2"), rub("2"), rub("1"), null, null, null) }, operationsSynced = true,
    ))

    private fun credit(id: Long, uid: InstrumentUid?, at: Instant) = operations.saveAll(listOf(Operation(
        "$at", id, null, at, OperationType.DIVIDEND, "", OperationState.EXECUTED, uid, null, null, rub("20"),
    )))

    private fun terms(record: LocalDate, buy: LocalDate, pay: LocalDate) =
        DividendRow(record.utc(), rub("10"), buy.utc(), pay.utc(), type = "Regular Cash")

    private fun reportOn(day: LocalDate) = ReportRow(day.utc(), day.year, 1, "Quarter")

    private fun check(key: CorporateKey, vararg rows: CorporateRow, checkedAt: Instant = asOf,
        window: EventWindow = EventWindow.of(d, key.kind), failure: CorporateFailure? = null,
    ) = checks.seed(CorporateCheck(key, window, checkedAt, checkedAt, rows.toList().takeIf { failure == null }, failure))

    private class Checks : CorporateEventsRepository {
        private val rows = mutableListOf<CorporateCheck>()
        var broken = false
        var failOn: CorporateKey? = null
        var reads = 0

        fun seed(check: CorporateCheck) { rows += check.copy(id = rows.size + 1L) }
        override fun append(check: CorporateCheck) = error("read must not publish observations")
        override fun history(keys: Set<CorporateKey>, asOf: Instant): Map<CorporateKey, List<CorporateCheck>> {
            check(failOn !in keys) { "synthetic history lookup failure" }
            return rows.filter { it.key in keys }.groupBy { it.key }
        }
        override fun pending(asOf: Instant): Map<InstrumentUid, LocalDate> {
            reads++
            check(!broken) { "synthetic corporate read failure" }
            return emptyMap()
        }
    }
}
