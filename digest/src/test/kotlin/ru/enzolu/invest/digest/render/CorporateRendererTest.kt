package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.PortfolioConsistency
import ru.enzolu.invest.analytics.corporate.Estimate
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.Match
import ru.enzolu.invest.analytics.corporate.Revision
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.rub
import ru.enzolu.invest.digest.collect.sberInstrument
import ru.enzolu.invest.digest.corporate.AccountCalendar
import ru.enzolu.invest.digest.corporate.CalendarAccount
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.corporate.DividendDetail
import ru.enzolu.invest.digest.corporate.DividendRevision
import ru.enzolu.invest.digest.corporate.ReportPeriod
import ru.enzolu.invest.digest.corporate.TimelineRow
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.moscowDate

class CorporateRendererTest {
    private val renderer = CorporateRenderer()
    private val asOf = Instant.parse("2026-12-13T16:10:00Z")
    private val d = asOf.moscowDate()
    private val a = InstrumentUid("never-print-a-uid")
    private val b = InstrumentUid("never-print-b-uid")
    private val snapshotAt = asOf.minusSeconds(60)
    private val emptyHistory = EventHistory.of(emptyList(), asOf)

    @Test
    fun `calendar separates today and groups shared reports by UID without merging cash`() {
        val quarter = ReportPeriod(2026, 4, "PERIOD_TYPE_QUARTER")
        val annual = ReportPeriod(2026, 1, "PERIOD_TYPE_ANNUAL")
        val commonReport = timeline(d.plusDays(14), DateRole.REPORT, a).copy(reportPeriod = quarter)
        val sameTickerOtherUid = commonReport.copy(uid = b)
        val otherPeriod = commonReport.copy(reportPeriod = annual)
        val first = account(1).copy(timeline = listOf(
            timeline(d.plusDays(31), DateRole.COUPON), commonReport, otherPeriod,
            timeline(d, DateRole.RECORD), timeline(d.plusDays(30), DateRole.OFFER),
            timeline(d.plusDays(14), DateRole.PAYMENT).copy(amount = rub("11"),
                estimate = Estimate(EstimateBasis.RETAIN, rub("11"), observedAt = snapshotAt)),
            timeline(d, DateRole.COUPON),
        ))
        val second = account(2).copy(timeline = listOf(commonReport, otherPeriod, sameTickerOtherUid,
            timeline(d.plusDays(14), DateRole.PAYMENT).copy(amount = rub("22"),
                estimate = Estimate(EstimateBasis.HISTORICAL, rub("22"), observedAt = asOf.minusSeconds(86400)))))

        val reply = renderer.render(CalendarPage.CALENDAR, view(first, second))

        reply shouldContain "<b>Календарь</b> · 13.12.2026 19:10 МСК"
        reply.substringBefore("Следующие 30 дней") shouldContain "Сегодня"
        reply.substringBefore("Следующие 30 дней") shouldContain "дата реестра"
        reply shouldContain "купон · сумма неизвестна"
        reply.lineSequence().count { "публикация отчёта" in it } shouldBe 3
        reply shouldContain "4-й квартал 2026"
        reply shouldContain "за 2026 год"
        reply shouldContain "11,00 ₽, если сохранить позицию"
        reply shouldContain "22,00 ₽ по снимку за последний день покупки: 12.12.2026 19:10 МСК"
        reply shouldContain "оферта"
        reply shouldNotContain "13.01.2027"
        reply shouldNotContain a.value
        reply shouldNotContain b.value
        reply shouldNotContain "broker-secret"
    }

    @Test
    fun `long labels and warnings cannot introduce HTML or inject a new line`() {
        val unsafe = "<a>&\n\r  " + "&".repeat(7000)
        val first = account(1, name = unsafe).copy(
            timeline = listOf(timeline(d, DateRole.REPORT).copy(label = unsafe)), warnings = listOf(unsafe),
        )

        val reply = renderer.render(CalendarPage.CALENDAR, view(first))

        reply shouldContain "&lt;a&gt;&amp;"
        reply shouldNotContain "<a>"
        reply shouldNotContain "\r"
        reply shouldNotContain " "
        reply shouldNotContain " "
        reply.lines().all { it.length <= 4096 } shouldBe true
        reply.lines().all { ("<b>" in it) == ("</b>" in it) } shouldBe true
    }

    @Test
    fun `dividend details distinguish a dated stale check from failed empty and unchecked`() {
        val failed = CorporateKey(a, CorporateKind.DIVIDEND)
        val stale = CorporateKey(b, CorporateKind.DIVIDEND)
        val empty = CorporateKey(InstrumentUid("empty"), CorporateKind.DIVIDEND)
        val unchecked = CorporateKey(InstrumentUid("unchecked"), CorporateKind.DIVIDEND)
        val row = terms(d.minusDays(1))
        val checkTime = Instant.parse("2026-12-10T10:12:00Z")
        val staleHistory = history(stale, checkTime, listOf(row))
        val first = account(1).copy(
            dividends = listOf(DividendDetail(b, "B", row, Estimate(EstimateBasis.TERMS), Match.UNRESOLVED, staleHistory)),
            histories = mapOf(failed to history(failed, asOf, null), stale to staleHistory,
                empty to history(empty, asOf, emptyList()), unchecked to emptyHistory),
            coverage = mapOf(failed to CorporateCoverage.FAILED, stale to CorporateCoverage.STALE,
                empty to CorporateCoverage.EMPTY, unchecked to CorporateCoverage.UNCHECKED),
        )

        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))

        reply shouldContain "проверка не удалась"
        reply shouldContain "данные устарели"
        reply shouldContain "Последняя успешная проверка: 10.12.2026 13:12 МСК."
        reply shouldContain "дивиденды: в проверенном расписании за этот период нет записей"
        reply shouldNotContain "проверено, событий нет"
        reply shouldContain "ещё не проверено"
        reply shouldContain "10,00 ₽ на акцию"
        reply shouldContain "Справочно"
        reply shouldNotContain "900,00 ₽"
    }

    @Test
    fun `empty command sections refer to checked schedules without calling an unavailable schedule empty`() {
        val dividend = CorporateKey(a, CorporateKind.DIVIDEND)
        val report = CorporateKey(a, CorporateKind.REPORT)
        val checked = account(1).copy(
            histories = mapOf(dividend to history(dividend, asOf, emptyList()), report to history(report, asOf, emptyList())),
            coverage = mapOf(dividend to CorporateCoverage.EMPTY, report to CorporateCoverage.EMPTY),
        )
        val warning = "Календарь недоступен: не удалось прочитать данные по акциям."
        val unavailable = account(2).copy(scheduleUnavailable = true, warnings = listOf(warning))

        val calendar = renderer.render(CalendarPage.CALENDAR, view(checked, unavailable))
        val dividends = renderer.render(CalendarPage.DIVIDENDS, view(checked, unavailable))
        val (checkedText, unavailableText) = dividends.substringAfter("<b>Счёт 1</b>").split("<b>Счёт 2</b>")

        calendar.lineSequence().count { it == "На этот период нет записей из проверенных расписаний." } shouldBe 2
        calendar shouldContain "отчёты: в проверенном расписании за этот период нет записей"
        calendar shouldContain warning
        checkedText shouldContain "Для этого счёта нет записей о дивидендах из проверенных расписаний."
        unavailableText shouldContain warning
        unavailableText shouldNotContain "нет записей"
    }

    @Test
    fun `a newer check with a different window is not the date of older reference terms`() {
        val key = CorporateKey(a, CorporateKind.DIVIDEND)
        val record = d.minusDays(2)
        val oldTerms = terms(record)
        val oldCheck = asOf.minusSeconds(86400)
        val evidence = EventHistory.of(listOf(
            CorporateCheck(key, EventWindow(record, record), oldCheck, oldCheck, listOf(oldTerms)),
            CorporateCheck(key, EventWindow(d, d), snapshotAt, snapshotAt, emptyList()),
            CorporateCheck(key, EventWindow(d, d), asOf, asOf, null, CorporateFailure.UNAVAILABLE),
        ), asOf)
        val first = account(1).copy(
            dividends = listOf(DividendDetail(a, "A", oldTerms, Estimate(EstimateBasis.TERMS), Match.UNRESOLVED, evidence)),
            histories = mapOf(key to evidence), coverage = mapOf(key to CorporateCoverage.FAILED),
        )

        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))

        reply shouldContain "Справочно: нет свежей проверки этой даты. Последняя успешная проверка: 13.12.2026 19:09 МСК."
        reply shouldContain "проверка не удалась · проверка 13.12.2026 19:10 МСК · последняя успешная проверка 13.12.2026 19:09 МСК"
        reply shouldNotContain "Данные от"
        reply shouldNotContain "данные от"
    }

    @Test
    fun `a stale cancellation is dated reference and an invalid date order is explicit`() {
        val stale = CorporateKey(a, CorporateKind.DIVIDEND)
        val row = terms(d.minusDays(1)).copy(lastBuy = d.utc(), payment = d.minusDays(3).utc(), type = "Cancelled")
        val evidence = history(stale, asOf.minusSeconds(3 * 86400), listOf(row))
        val first = account(1).copy(dividends = listOf(
            DividendDetail(a, "A", row, Estimate(EstimateBasis.TERMS), Match.NO_LINK, evidence),
        ))

        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))

        reply shouldContain "не согласуется с датой реестра"
        reply shouldContain "Справочно: в последней полученной строке указана отмена"
        reply shouldContain "10.12.2026 19:10 МСК"
    }

    @Test
    fun `dividends label disputed dates and do not add possible booked cash to expected payments`() {
        val record = d.minusDays(1)
        val disputed = terms(record).copy(payment = record.plusDays(2).utc().plusSeconds(22 * 3600L))
        val previous = terms(d.minusDays(3))
        val cancelled = DividendRow(previous.at, null, type = "Cancelled")
        val missing = terms(d.minusDays(6))
        val first = account(1).copy(dividends = listOf(
            DividendDetail(a, "A", disputed, Estimate(EstimateBasis.HISTORICAL, rub("900")), Match.UNRESOLVED, emptyHistory),
            DividendDetail(b, "B", cancelled, Estimate(EstimateBasis.TERMS), Match.NO_LINK, emptyHistory),
            DividendDetail(b, "C", terms(d), Estimate(EstimateBasis.HISTORICAL), Match.LIKELY, emptyHistory),
        ), revisions = listOf(
            DividendRevision(a, "A", Revision(missing.day, asOf, RevisionKind.MISSING, missing, null)),
            DividendRevision(b, "B", Revision(previous.day, asOf, RevisionKind.CANCELLED, previous, cancelled)),
        ))

        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))

        reply shouldContain "дата неоднозначна"
        reply shouldContain "Связь с зачислением не установлена"
        reply shouldContain "Вероятное зачисление найдено в сохранённых операциях."
        reply shouldContain "отмена не подтверждена"
        reply shouldContain "отмен"
        reply shouldNotContain "900,00 ₽"
    }

    @Test
    fun `income groups signed subtotals by account and currency and lists five latest rows`() {
        val rubRows = (1..5).map { operation(1, "rub-$it", snapshotAt.minusSeconds(it.toLong()), a, rub("20")) }
        val usd = Money.of("-5", CurrencyCode.USD)
        val recentCoupon = operation(1, "coupon", snapshotAt, null, usd, OperationType.COUPON)
        val first = account(1).copy(booked = rubRows + recentCoupon)
        val other = account(2).copy(booked = listOf(operation(2, "other", snapshotAt, a, rub("400"))))

        val reply = renderer.render(CalendarPage.INCOME, view(first, other))
        val firstBody = reply.substringAfter("<b>Счёт 1</b>").substringBefore("<b>Счёт 2</b>")

        reply shouldContain "<b>Доходы</b> · 13.12.2026 19:10 МСК"
        reply shouldContain "01.01.2026"
        firstBody shouldContain "13.12.2026 19:09 МСК"
        firstBody shouldContain "RUB: дивиденды +100,00 ₽"
        firstBody shouldContain "USD: дивиденды: записей нет · купоны -5,00 $"
        firstBody.lineSequence().count { it.startsWith("•") } shouldBe 5
        firstBody shouldContain "Инструмент не определён"
        firstBody shouldContain "позиции в снимке нет"
        firstBody shouldNotContain "400,00 ₽"
        reply.substringAfter("<b>Счёт 2</b>") shouldContain "+400,00 ₽"
    }

    @Test
    fun `income explains stale and missing cutoffs even when no bookings are visible`() {
        val stale = account(1, takenAt = asOf.minusSeconds(86400))
        val missing = account(2, takenAt = null)

        val reply = renderer.render(CalendarPage.INCOME, view(stale, missing))

        reply shouldContain "12.12.2026 19:10 МСК"
        reply shouldContain "неполны"
        reply shouldContain "нет сохранённого снимка"
        reply shouldNotContain "0,00 ₽"
    }

    private fun view(vararg accounts: AccountCalendar) = CalendarView(asOf, accounts.toList())

    private fun account(id: Long, name: String = "Счёт $id", takenAt: Instant? = snapshotAt): AccountCalendar {
        val instrument = sberInstrument(asOf).copy(uid = a)
        val known = mapOf(a to instrument)
        val account = Account(id, "broker-secret-$id", AccountKind.REAL, name, true)
        val snapshot = takenAt?.let { PortfolioSnapshot(id, it.moscowDate(), it, rub("0"), rub("0"),
            emptyList(), operationsSynced = true) }
        val sync = snapshot?.let { AccountSync(account, it, PortfolioConsistency.check(it, known), known, 0) }
        return AccountCalendar(CalendarAccount("A$id", sync, listOfNotNull(snapshot), emptyList(), known, name),
            emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
    }

    private fun timeline(date: LocalDate, role: DateRole, uid: InstrumentUid = a) =
        TimelineRow(date, role, uid, "Одинаковый тикер", null)

    private fun terms(day: LocalDate) = DividendRow(day.utc(), rub("10"), day.minusDays(1).utc(), day.plusDays(3).utc())
    private fun LocalDate.utc(): Instant = atStartOfDay(UTC).toInstant()

    private fun history(key: CorporateKey, at: Instant, rows: List<DividendRow>?) = EventHistory.of(listOf(CorporateCheck(
        key, EventWindow.of(d, key.kind), at, at, rows, if (rows == null) CorporateFailure.UNAVAILABLE else null,
    )), asOf)

    private fun operation(id: Long, opId: String, ts: Instant, uid: InstrumentUid?, amount: Money,
        type: OperationType = OperationType.DIVIDEND) =
        Operation(opId, id, null, ts, type, "", OperationState.EXECUTED, uid, null, null, amount)
}
