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
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.config.toWebCalendar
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

    private fun rub(value: String) = Money.of(value, CurrencyCode.RUB)
}
