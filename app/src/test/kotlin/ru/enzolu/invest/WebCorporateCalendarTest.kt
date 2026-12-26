package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.corporate.Estimate
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.Match
import ru.enzolu.invest.analytics.corporate.Revision
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.config.filtered
import ru.enzolu.invest.config.toWebCalendar
import ru.enzolu.invest.digest.corporate.DividendRevision
import tools.jackson.databind.json.JsonMapper
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.corporate.AccountCalendar
import ru.enzolu.invest.digest.corporate.CalendarAccount
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.corporate.DividendDetail
import ru.enzolu.invest.digest.corporate.TimelineRow
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind

class WebCorporateCalendarTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val uid = InstrumentUid("uid")

    @org.junit.jupiter.api.Test
    fun `calendar mapper keeps timeline dividends operations and filters dates`() {
        val account = AccountCalendar(
            CalendarAccount("A1", null, emptyList(), emptyList(), emptyMap(), "Broker"),
            timeline = listOf(TimelineRow(LocalDate.of(2026, 12, 20), DateRole.PAYMENT, uid, "SBER", rub("10"))),
            dividends = listOf(DividendDetail(uid, "SBER", DividendRow(now, rub("2")), Estimate(EstimateBasis.TERMS), Match.NO_LINK, EventHistory.of(emptyList(), now))),
            booked = emptyList(), warnings = listOf("schedule warning"), histories = emptyMap(),
        )

        val response = CalendarView(now, listOf(account)).toWebCalendar(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 20))

        response.state shouldBe "PARTIAL"
        response.accounts.single().timeline.single().amount?.amount shouldBe "10.000000000"
        response.accounts.single().dividends.single().estimateBasis shouldBe "TERMS"
        response.warnings shouldBe listOf("schedule warning")
    }

    @org.junit.jupiter.api.Test
    fun `empty calendar is explicitly unavailable`() {
        CalendarView(now, emptyList()).toWebCalendar().state shouldBe "UNAVAILABLE"
    }

    @org.junit.jupiter.api.Test
    fun `calendar mapper exposes coverage and revisions for advanced views`() {
        val instrument = Instrument(
            uid, "figi", "SBER", "TQBR", null, InstrumentType.SHARE, "Сбербанк", null, 1,
            CurrencyCode.RUB, null, emptySet(), null, now,
        )
        val account = AccountCalendar(
            CalendarAccount("A1", null, emptyList(), emptyList(), mapOf(uid to instrument), "Broker"),
            timeline = emptyList(), dividends = emptyList(), booked = emptyList(), warnings = emptyList(), histories = emptyMap(),
            coverage = mapOf(CorporateKey(uid, CorporateKind.DIVIDEND) to CorporateCoverage.PARTIAL),
            revisions = listOf(ru.enzolu.invest.digest.corporate.DividendRevision(
                uid, "SBER", Revision(LocalDate.of(2026, 12, 20), now, RevisionKind.CHANGED, null, null),
            )),
        )

        val response = CalendarView(now, listOf(account)).toWebCalendar()

        response.accounts.single().coverage.single().key shouldBe "SBER · DIVIDEND"
        response.accounts.single().coverage.single().state shouldBe "PARTIAL"
        response.accounts.single().revisions.single().kind shouldBe "CHANGED"
    }

    @org.junit.jupiter.api.Test
    fun `history exposes dated old and new terms without making a cancellation into a new payment`() {
        val prior = DividendRow(now, rub("5"), payment = now.plusSeconds(86400))
        val current = DividendRow(now.plusSeconds(86400), rub("7"), payment = now.plusSeconds(3 * 86400))
        val later = now.plusSeconds(10)
        val changed = DividendRevision(uid, "TEST", Revision(current.day, now, RevisionKind.CHANGED, prior, current))
        val cancelled = DividendRevision(uid, "TEST", Revision(
            current.day, later, RevisionKind.CANCELLED, current, current.copy(type = "Cancelled"),
        ))
        val unknown = DividendRevision(uid, "TEST", Revision(current.day, later, RevisionKind.CONFLICT, null, null))
        val account = AccountCalendar(
            CalendarAccount("A1", null, emptyList(), emptyList(), emptyMap(), "Broker"),
            timeline = emptyList(), dividends = emptyList(), booked = emptyList(), warnings = listOf("Недостаточно данных"),
            histories = emptyMap(), revisions = listOf(changed, cancelled, unknown),
        )
        val response = CalendarView(later, listOf(account)).toWebCalendar()
        val mapper = JsonMapper.builder().build()
        val rows = mapper.readTree(mapper.writeValueAsBytes(response.accounts.single().revisions))
            .associateBy { it.path("kind").asString() }
        val changedRow = rows.getValue("CHANGED")
        val cancelledRow = rows.getValue("CANCELLED")
        val unknownRow = rows.getValue("CONFLICT")
        changedRow.path("label").asString() shouldBe "TEST"
        changedRow.path("previousDate").asString() shouldBe "2026-12-20"
        changedRow.path("currentDate").asString() shouldBe "2026-12-21"
        changedRow.path("previousPaymentDate").asString() shouldBe "2026-12-21"
        changedRow.path("currentPaymentDate").asString() shouldBe "2026-12-23"
        changedRow.path("previousAmount").path("amount").asString() shouldBe "5.000000000"
        changedRow.path("currentAmount").path("amount").asString() shouldBe "7.000000000"
        cancelledRow.path("detectedAt").asString() shouldBe later.toString()
        cancelledRow.path("currentPaymentDate").isNull shouldBe true
        cancelledRow.path("currentAmount").isNull shouldBe true
        unknownRow.path("previousDate").isNull shouldBe true
        unknownRow.path("currentDate").isNull shouldBe true
        response.state shouldBe "PARTIAL"
        response.accounts.single().revisions.first().detectedAt shouldBe later.toString()
    }

    @org.junit.jupiter.api.Test
    fun `calendar filters revisions by the selected instrument and exact account only`() {
        val event = Revision(now.atOffset(ZoneOffset.UTC).toLocalDate(), now, RevisionKind.CHANGED, null, null)
        val account = AccountCalendar(
            CalendarAccount("A1", null, emptyList(), emptyList(), emptyMap(), "Main"),
            timeline = emptyList(), dividends = emptyList(), booked = emptyList(), warnings = emptyList(),
            histories = emptyMap(), revisions = listOf(
                DividendRevision(uid, "TEST", event),
                DividendRevision(InstrumentUid("another"), "OTHER", event),
                DividendRevision(uid, "TEST", event.copy(kind = RevisionKind.MISSING)),
            ),
        )
        val second = account.copy(account = account.account.copy(ref = "A10", label = "Main 2"))
        val source = CalendarView(now, listOf(account, second)).toWebCalendar()
        val selected = source.filtered(account = "A1", instrument = "test", status = "CHANGED")
        selected.accounts.map { it.ref } shouldBe listOf("A1")
        selected.accounts.single().revisions.map { it.kind } shouldBe listOf("CHANGED")
        source.filtered(account = "Main").accounts.map { it.ref } shouldBe listOf("A1")
        source.filtered(instrument = "absent").accounts.all { it.revisions.isEmpty() } shouldBe true
        val duplicateNames = source.copy(accounts = source.accounts.map { it.copy(name = "Main") })
        duplicateNames.filtered(account = "Main").accounts.isEmpty() shouldBe true
    }

    @org.junit.jupiter.api.Test
    fun `only active unambiguous terms can set a payout date`() {
        val prior = DividendRow(now, rub("5"), payment = now.plusSeconds(86400))
        val cancelled = prior.copy(type = "Cancelled")
        val ambiguous = prior.copy(payment = Instant.parse("2026-12-21T23:00:00Z"))
        val key = CorporateKey(uid, CorporateKind.DIVIDEND)
        fun detail(row: DividendRow, current: List<DividendRow>): DividendDetail {
            val check = CorporateCheck(key, EventWindow.of(row.day, key.kind), now, now, current)
            return DividendDetail(uid, "TEST", row, Estimate(EstimateBasis.TERMS), Match.NO_LINK, EventHistory.of(listOf(check), now))
        }
        val account = AccountCalendar(
            CalendarAccount("A1", null, emptyList(), emptyList(), emptyMap(), "Main"),
            timeline = emptyList(), dividends = listOf(
                detail(prior, listOf(prior)), detail(cancelled, listOf(cancelled)), detail(prior, emptyList()),
                detail(ambiguous, listOf(ambiguous)),
            ),
            booked = emptyList(), warnings = emptyList(), histories = emptyMap(),
            coverage = mapOf(key to CorporateCoverage.PARTIAL),
        )
        val result = CalendarView(now, listOf(account)).toWebCalendar().accounts.single()
        result.dividends.map { it.paymentDate } shouldBe listOf("2026-12-21", null, null, null)
        result.dividends.map { it.availability } shouldBe listOf(null, "CANCELLED", "MISSING", null)
        result.coverage.single().key shouldBe "Инструмент не определён · DIVIDEND"
    }

    private fun rub(value: String) = Money.of(value, CurrencyCode.RUB)
}
