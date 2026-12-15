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

        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view(first))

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

        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view(first))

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

        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view(first))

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

        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view(first))

        reply shouldContain "дата неоднозначна"
        reply shouldContain "Связь с зачислением не установлена"
        reply shouldContain "Вероятное зачисление найдено в сохранённых операциях."
        reply shouldContain "отмена не подтверждена"
        reply shouldContain "отмен"
        reply shouldNotContain "900,00 ₽"
    }

    @Test
    fun `dividends report independent signed cash by currency even without schedule or UID`() {
        val first = account(1).copy(booked = listOf(
            operation(1, "paid", snapshotAt, a, rub("12")),
            operation(1, "refund", snapshotAt, a, rub("-2")),
            operation(1, "foreign", snapshotAt, null, Money.of("4", CurrencyCode.USD)),
            operation(1, "bond", snapshotAt, a, rub("70"), OperationType.COUPON),
        ), scheduleUnavailable = true)
        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))
        reply shouldContain "Дивиденды по операциям с 01.01.2026"
        reply shouldContain "RUB: +10,00 ₽"
        reply shouldContain "USD: +4,00 $"
        reply shouldContain "13.12.2026"
        reply shouldContain "Инструмент не определён"
        reply shouldContain "-2,00 ₽"
        reply shouldNotContain "70,00 ₽"
        reply shouldNotContain a.value
    }

    @Test
    fun `monthly summary separates reference conditional and historical estimates and excludes matched cash`() {
        val key = CorporateKey(a, CorporateKind.DIVIDEND)
        val legacy = terms(d.minusDays(2))
        val historical = terms(d.minusDays(1))
        val retain = terms(d.plusDays(3))
        val next = terms(d.plusDays(18))
        val linked = terms(d)
        val unknown = terms(d.plusDays(2))
        val evidence = history(key, asOf, listOf(legacy, historical, retain, next, linked, unknown))
        fun item(row: DividendRow, basis: EstimateBasis, amount: String? = null) =
            DividendDetail(a, "Long label", row, Estimate(basis, amount?.let(::rub)), Match.NO_LINK, evidence)
        val first = account(1).copy(dividends = listOf(
            item(next, EstimateBasis.RETAIN, "70"), item(retain, EstimateBasis.RETAIN, "30"),
            item(legacy, EstimateBasis.INCOMPLETE).copy(legacyScenario =
                ru.enzolu.invest.analytics.corporate.LegacyScenario(2.toBigDecimal(), d.minusDays(3))),
            item(historical, EstimateBasis.HISTORICAL, "40"),
            item(linked, EstimateBasis.HISTORICAL, "90").copy(match = Match.LIKELY),
            item(unknown, EstimateBasis.TERMS),
        ))
        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))
        val december = reply.substringAfter("Декабрь 2026").substringBefore("Январь 2027")
        december shouldContain "Справочно по операциям: 20,00 ₽"
        december shouldContain "При сохранении позиции: 30,00 ₽"
        december shouldContain "По истории владения: 40,00 ₽"
        december shouldContain "сумма неизвестна"
        december shouldContain "14.12 · SBER"
        december shouldNotContain "90,00 ₽"
        december shouldNotContain "70,00 ₽"
        reply.substringAfter("Январь 2027") shouldContain "При сохранении позиции: 70,00 ₽"
        reply shouldNotContain "Последний день покупки"
        reply shouldNotContain "Оценка по счёту"
        reply shouldContain "до налогов"
        reply shouldContain "предварительные"
        val stale = renderer.render(CalendarPage.DIVIDENDS, view(first.copy(account = account(1, takenAt =
            snapshotAt.minusSeconds(86400)).account)))
        stale shouldNotContain "20,00 ₽"
        stale shouldNotContain "30,00 ₽"
        stale shouldNotContain "40,00 ₽"
    }

    @Test
    fun `summary limits recent lines but includes all signed operations in the correct period`() {
        val first = account(1).copy(booked = (1..5).map { offset ->
            operation(1, "credit-$offset", snapshotAt.minusSeconds(offset * 86400L), a, rub("10"))
        } + operation(1, "adjustment", snapshotAt.minusSeconds(89 * 86400L), a, rub("-3")) +
            operation(1, "old", snapshotAt.minusSeconds(90 * 86400L), a, rub("40")))
        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))
        reply shouldContain "RUB: +87,00 ₽"
        reply shouldContain "За 90 дней: +47,00 ₽"
        reply.lines().count { it.startsWith("•") } shouldBe 3
        reply shouldNotContain "+40,00 ₽"
    }

    @Test
    fun `January preview includes December without changing year history or admitting post snapshot credits`() {
        val at = Instant.parse("2027-01-03T08:00:00Z")
        val jan = operation(1, "jan", at, a, rub("15"))
        val dec = operation(1, "dec", at.minusSeconds(5 * 86400L), a, rub("35"))
        val first = account(1, takenAt = at)
        val ledger = listOf(dec, jan, jan.copy(ts = at.plusSeconds(5)), dec.copy(accountId = 2),
            dec.copy(rawType = "OPERATION_TYPE_DIVIDEND_TRANSFER"))
        val saved = first.copy(booked = listOf(jan), account = first.account.copy(operations = ledger))
        val view = CalendarView(at.plusSeconds(30), listOf(saved))
        val reply = renderer.render(CalendarPage.DIVIDENDS, view)
        reply shouldContain "RUB: +15,00 ₽"
        reply shouldContain "За 90 дней: +50,00 ₽"
        reply shouldContain "29.12.2026 · SBER · +35,00 ₽"
        renderer.render(CalendarPage.DIVIDEND_HISTORY, view) shouldNotContain "35,00 ₽"
        val onlyDecember = saved.copy(booked = emptyList(), account = saved.account.copy(operations = listOf(dec)))
        val january = renderer.render(CalendarPage.DIVIDENDS, CalendarView(at, listOf(onlyDecember)))
        january shouldContain "С начала года дивидендов в сохранённых операциях нет."
        january shouldContain "За 90 дней: +35,00 ₽"
    }

    @Test
    fun `past unverified record distinguishes unknown entitlement from a booked credit`() {
        val key = CorporateKey(a, CorporateKind.DIVIDEND)
        val row = terms(d.minusDays(6))
        val first = account(1).copy(booked = listOf(operation(1, "cash", snapshotAt, a, rub("30"))),
            dividends = listOf(DividendDetail(a, "Share", row, Estimate(EstimateBasis.INCOMPLETE), Match.UNRESOLVED,
                history(key, asOf, listOf(row)))))
        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view(first))
        reply shouldContain "Не удалось рассчитать выплату по этому реестру"
        reply shouldNotContain "Сумма по счёту неизвестна"
        renderer.render(CalendarPage.DIVIDEND_HISTORY, view(first)) shouldContain "SBER · +30,00 ₽"
    }

    @Test
    fun `dividend history lists the whole year including credits outside the recent preview`() {
        val first = account(1).copy(booked = (1..6).map { offset ->
            operation(1, "credit-$offset", snapshotAt.minusSeconds(offset * 86400L), a, rub("10"))
        } + operation(1, "old", snapshotAt.minusSeconds(95 * 86400L), a, rub("40")))
        val reply = renderer.render(CalendarPage.DIVIDEND_HISTORY, view(first))
        reply shouldContain "RUB: +100,00 ₽"
        reply shouldContain "07.12.2026"
        reply.lines().count { it.startsWith("•") } shouldBe 7
        reply shouldContain "+40,00 ₽"
    }

    @Test
    fun `dividend summary counts ambiguous full checks and still reports the conflict`() {
        val key = CorporateKey(a, CorporateKind.DIVIDEND)
        val other = CorporateKey(b, CorporateKind.DIVIDEND)
        val row = terms(d)
        val first = account(1).copy(
            coverage = mapOf(key to CorporateCoverage.AMBIGUOUS, other to CorporateCoverage.EMPTY),
            histories = mapOf(key to history(key, asOf, listOf(row, row.copy(payment = d.plusDays(5).utc()))),
                other to history(other, asOf, emptyList())),
        )
        val reply = renderer.render(CalendarPage.DIVIDENDS, view(first))
        reply shouldContain "Проверено расписаний: 2 из 2"
        reply shouldContain "противоречивые или неоднозначные данные"
    }

    @Test
    fun `upcoming totals exclude past payments linked credits and unknown amounts and group fresh checks`() {
        val future = terms(d.plusDays(2))
        val past = terms(d.minusDays(8))
        val unknown = terms(d.plusDays(1))
        val linked = terms(d.minusDays(1))
        val key = CorporateKey(a, CorporateKind.DIVIDEND)
        val other = CorporateKey(b, CorporateKind.DIVIDEND)
        val observed = history(key, asOf, listOf(future, past, unknown, linked))
        fun item(row: DividendRow, label: String, amt: Money?, match: Match = Match.NO_LINK) =
            DividendDetail(a, label, row, Estimate(EstimateBasis.RETAIN, amt, observedAt = snapshotAt), match, observed)
        val first = account(1).copy(dividends = listOf(item(past, "Old", rub("90")), item(future, "Later", rub("30")),
            item(unknown, "Soon", null), item(linked, "Credited", rub("50"), Match.LIKELY)),
            coverage = mapOf(key to CorporateCoverage.FRESH, other to CorporateCoverage.FRESH),
            histories = mapOf(key to observed, other to history(other, asOf, listOf(future))))
        val reply = renderer.render(CalendarPage.DIVIDEND_DETAILS, view(first))
        reply shouldContain "Ближайшие выплаты по графику"
        reply shouldContain "Итого по оценённым: 30,00 ₽ до налогов"
        reply shouldContain "оценено 1 из 2"
        reply shouldContain "Прошедшие даты выплат"
        (reply.indexOf("Soon") in 1 until reply.indexOf("Later")) shouldBe true
        (reply.indexOf("Later") in 1 until reply.indexOf("Old")) shouldBe true
        reply.lineSequence().count { "Тип выплаты не указан" in it } shouldBe 1
        reply.lineSequence().count { "дивиденды: проверено" in it } shouldBe 0
        reply shouldContain "13.12.2026 19:10 МСК"
        reply shouldNotContain "связь с выплатой не найдена"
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
