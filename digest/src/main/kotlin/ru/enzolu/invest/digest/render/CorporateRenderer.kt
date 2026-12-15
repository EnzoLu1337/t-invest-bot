package ru.enzolu.invest.digest.render

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.corporate.DividendIncome
import ru.enzolu.invest.analytics.corporate.Estimate
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.analytics.corporate.Match
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.digest.corporate.AccountCalendar
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.corporate.CalendarSnapshotCoverage
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.corporate.DividendDetail
import ru.enzolu.invest.digest.corporate.DividendRevision
import ru.enzolu.invest.digest.corporate.ReportPeriod
import ru.enzolu.invest.digest.corporate.TIMELINE_ORDER
import ru.enzolu.invest.digest.corporate.TimelineRow
import ru.enzolu.invest.digest.corporate.label
import ru.enzolu.invest.digest.corporate.providerDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** Command replies keep each escaped HTML label on a single bounded line for Telegram's normal reply splitter. */
class CorporateRenderer {
    fun render(page: CalendarPage, view: CalendarView): String = buildList {
        val title = when (page) {
            CalendarPage.CALENDAR -> "Календарь"
            CalendarPage.DIVIDENDS -> "Дивиденды"
            CalendarPage.INCOME -> "Доходы"
        }
        add("<b>$title</b> · ${time(view.asOf)}")
        if (view.accounts.isEmpty()) {
            add("Нет активных счетов в охвате календаря.")
        } else when (page) {
            CalendarPage.CALENDAR -> calendar(view)
            CalendarPage.DIVIDENDS -> dividends(view)
            CalendarPage.INCOME -> income(view)
        }
    }.joinToString("\n")

    private fun MutableList<String>.calendar(view: CalendarView) {
        val today = view.asOf.moscowDate()
        add("Даты по графикам Т-Банка и MOEX. Дата зачисления на счёт может отличаться.")
        val entries = view.accounts.flatMap { calendar -> calendar.timeline.map { it to calendar.account.label } }
            .filter { (row, _) -> row.date in today..today.plusDays(30) }
            .sortedWith(compareBy(TIMELINE_ORDER) { it.first })
        val reports = mutableSetOf<Triple<LocalDate, InstrumentUid, ReportPeriod?>>()
        fun section(title: String, dates: ClosedRange<LocalDate>) {
            add("")
            add("<b>$title</b>")
            val rows = entries.filter { (row, _) -> row.date in dates }
            if (rows.isEmpty()) add("На этот период нет записей из проверенных расписаний.")
            for ((row, account) in rows) {
                if (row.role == DateRole.REPORT && !reports.add(Triple(row.date, row.uid, row.reportPeriod))) continue
                add(timelineLine(row, account))
            }
        }
        section("Сегодня · ${RuFormat.date(today)}", today..today)
        section("Следующие 30 дней", today.plusDays(1)..today.plusDays(30))
        for (calendar in view.accounts) {
            val coverage = calendar.checkLines(showFresh = false)
            val notes = calendar.warnings + calendar.bondWarnings
            if (coverage.isEmpty() && notes.isEmpty()) continue
            add("")
            add(accountHeading(calendar))
            addAll(notes.map(::safeText))
            addAll(coverage)
        }
    }

    private fun MutableList<String>.dividends(view: CalendarView) {
        add("По графику Т-Банка. Дата зачисления на счёт может отличаться.")
        for (calendar in view.accounts) {
            add("")
            add(accountHeading(calendar))
            addAll(calendar.warnings.map(::safeText))
            addAll(calendar.checkLines(kind = CorporateKind.DIVIDEND, showFresh = true))
            if (calendar.dividends.isEmpty() && !calendar.scheduleUnavailable) {
                add("Для этого счёта нет записей о дивидендах из проверенных расписаний.")
            }
            for (detail in calendar.dividends) addAll(dividendLines(detail))
            if (calendar.revisions.isNotEmpty()) add("<b>Изменения за последние 14 дней</b>")
            for (revision in calendar.revisions) addAll(revisionLines(revision))
        }
    }

    private fun MutableList<String>.income(view: CalendarView) {
        add("С ${RuFormat.date(view.asOf.moscowDate().withDayOfYear(1))} · суммы по операциям, без оценки налогов.")
        for (calendar in view.accounts) {
            add("")
            add(accountHeading(calendar))
            val snapshot = calendar.account.current?.snapshot
            val coverage = calendar.account.snapshotCoverage(view.asOf)
            if (snapshot == null || coverage == CalendarSnapshotCoverage.MISSING) {
                add("Операции не показаны: нет сохранённого снимка на этот момент.")
                continue
            }
            add("Операции учтены по ${time(snapshot.takenAt)} включительно.")
            when (coverage) {
                CalendarSnapshotCoverage.STALE -> add("Данные неполны: снимок устарел, часть зачислений может отсутствовать.")
                CalendarSnapshotCoverage.PARTIAL -> add("Данные неполны: последняя сверка операций или снимка не подтверждена.")
                else -> Unit
            }
            if (calendar.booked.isEmpty()) {
                add("В сохранённых операциях нет дивидендов и купонов за этот период.")
                continue
            }
            for ((currency, totals) in DividendIncome.totals(calendar.booked).toList().sortedBy { it.first.code }) {
                val rows = calendar.booked.filter { it.amount.currency == currency }
                fun subtotal(label: String, type: OperationType, amount: Money): String =
                    if (rows.any { it.type == type }) "$label ${signedMoney(amount)}" else "$label: записей нет"
                add("${currency.code}: ${subtotal("дивиденды", OperationType.DIVIDEND, totals.dividends)} · " +
                    subtotal("купоны", OperationType.COUPON, totals.coupons))
            }
            add("<b>Последние операции</b>")
            val held = snapshot.positions.filter { it.quantity.signum() != 0 }.mapTo(mutableSetOf()) { it.instrumentUid }
            for (op in calendar.booked.sortedWith(compareByDescending { it.ts }).take(5)) {
                val label = op.instrumentUid?.let { calendar.account.known[it]?.let { _ -> calendar.account.label(it) } }
                val suffix = if (label != null && op.instrumentUid !in held) " · позиции в снимке нет" else ""
                val type = if (op.type == OperationType.DIVIDEND) "дивиденд" else "купон"
                add("• ${time(op.ts)} · $type · ${safeText(label ?: "Инструмент не определён")} · ${signedMoney(op.amount)}$suffix")
            }
        }
    }

    private fun timelineLine(row: TimelineRow, account: String): String {
        val role = when (row.role) {
            DateRole.LAST_BUY -> "последний день покупки"
            DateRole.RECORD -> "дата реестра"
            DateRole.PAYMENT -> "дата выплаты по графику"
            DateRole.REPORT -> "публикация отчёта по графику"
            DateRole.COUPON -> "купон"
            DateRole.AMORTIZATION -> "амортизация"
            DateRole.MATURITY -> "погашение"
            DateRole.OFFER -> "оферта"
        }
        val amount = when (row.role) {
            DateRole.PAYMENT -> " · ${row.perShare.perShare()}" + paymentEstimate(row.estimate)
            DateRole.REPORT -> row.reportPeriod?.let { " · ${reportPeriod(it)}" }.orEmpty()
            DateRole.COUPON, DateRole.AMORTIZATION, DateRole.MATURITY ->
                " · ${row.amount?.let(::money) ?: "сумма неизвестна"}"
            else -> ""
        }
        val owner = if (row.role == DateRole.REPORT) "" else " · ${safeText(account)}"
        return "• ${RuFormat.date(row.date)} · $role$amount · ${safeText(row.label)}$owner"
    }

    private fun paymentEstimate(estimate: Estimate?): String {
        val amount = estimate?.amount ?: return " · без оценки по счёту"
        val basis = when (estimate.basis) {
            EstimateBasis.RETAIN -> ", если сохранить позицию"
            EstimateBasis.RECONSTRUCTED -> " по операциям на ${RuFormat.date(requireNotNull(estimate.cutoff))}"
            EstimateBasis.HISTORICAL -> {
                val observed = estimate.observedAt ?: return " · без оценки по счёту"
                " по снимку за последний день покупки: ${time(observed)}"
            }
            else -> return " · без оценки по счёту"
        }
        return " · оценка по счёту ${money(amount)}$basis (до налогов)"
    }

    private fun reportPeriod(period: ReportPeriod): String {
        val year = period.year.takeIf { it > 0 }?.toString() ?: "год не указан"
        return when (period.type) {
            "PERIOD_TYPE_QUARTER" -> if (period.number in 1..4) "${period.number}-й квартал $year" else "квартал не указан · $year"
            "PERIOD_TYPE_SEMIANNUAL" -> if (period.number in 1..2) "${period.number}-е полугодие $year" else "полугодие не указано · $year"
            "PERIOD_TYPE_ANNUAL" -> if (period.year > 0) "за $year год" else "годовой · $year"
            else -> "период не уточнён · $year"
        }
    }

    private fun dividendLines(detail: DividendDetail): List<String> = buildList {
        val row = detail.row
        val history = detail.history
        val ambiguous = row.day in history.ambiguous
        val active = history.active.filterIsInstance<DividendRow>().any { it.day == row.day }
        val checked = if (history.fresh(row.day)) "" else history.success?.completedAt
            ?.let { " Последняя успешная проверка: ${time(it)}." }.orEmpty()
        val cancelled = row.type == "Cancelled" && !ambiguous
        val state = when {
            ambiguous -> "Справочно: противоречивые наблюдения.$checked"
            cancelled && history.fresh(row.day) -> "Отменён по данным Т-Банка."
            cancelled -> "Справочно: в последней полученной строке указана отмена.$checked"
            !history.fresh(row.day) -> "Справочно: нет свежей проверки этой даты.$checked"
            !active -> "Справочно: строки больше нет в текущем расписании."
            row.type.isBlank() -> "Тип выплаты не указан; условия предварительные."
            row.type == "Return of Capital" -> "Тип выплаты: возврат капитала."
            row.type == "Daily Accrual" -> "Тип выплаты: ежедневное начисление."
            row.type != "Regular Cash" -> "Тип выплаты не распознан."
            else -> null
        }
        add("• <b>${safeText(detail.label)}</b> · ${row.amount.perShare()}")
        add(termsLine(row))
        if (state != null) add(state)
        if (cancelled) return@buildList
        val estimate = detail.estimate
        val pieces = estimate.pieces
        val cutoff = estimate.cutoff
        val perShare = row.amount
        if (pieces != null && cutoff != null && perShare != null) {
            val calculation = "${RuFormat.quantity(pieces)} × ${money(perShare)} = ${money(perShare * pieces)}"
            if (estimate.basis == EstimateBasis.LEDGER_ONLY) {
                add("По доступным операциям на ${RuFormat.date(cutoff)}: $calculation до налогов. Начальный остаток не подтверждён.")
            } else if (estimate.basis == EstimateBasis.RECONSTRUCTED) {
                add("По операциям на ${RuFormat.date(cutoff)}: $calculation до налогов. Остаток сверен по снимкам.")
            }
        }
        detail.credit?.let { credit ->
            val label = if (detail.match == Match.LIKELY) "Вероятное зачисление" else "Возможное совпадение"
            add("$label: ${money(credit.amount)}, ${RuFormat.date(credit.day)}.")
        }
        when (detail.match) {
            Match.LIKELY -> if (detail.credit == null) add("Вероятное зачисление найдено в сохранённых операциях.")
            Match.UNRESOLVED -> add("Связь с зачислением не установлена; сумму по счёту не прибавляем.")
            Match.NO_LINK -> add("В сохранённых операциях связь с выплатой не найдена.")
        }
        if (estimate.basis == EstimateBasis.LEDGER_ONLY || estimate.basis == EstimateBasis.RECONSTRUCTED) return@buildList
        val amount = estimate.amount?.takeIf {
            detail.match == Match.NO_LINK && row.payment?.providerDate()?.let { day -> day >= row.day } == true
        }
        val basis = when (estimate.basis) {
            EstimateBasis.RETAIN -> "если сохранить позицию"
            EstimateBasis.HISTORICAL -> "по снимку за последний день покупки"
            EstimateBasis.RECONSTRUCTED -> "по операциям между снимками"
            EstimateBasis.LEDGER_ONLY -> "начальный остаток не подтверждён"
            EstimateBasis.MISSING_SNAPSHOT -> "нет сохранённого снимка за нужную дату"
            EstimateBasis.MOVEMENT -> "в последний день покупки были операции, которые могли изменить позицию"
            EstimateBasis.INCOMPLETE -> "снимок или история операций неполны"
            EstimateBasis.TERMS -> "условия выплаты не позволяют оценить сумму"
        }
        val observed = estimate.observedAt?.let { " · снимок ${time(it)}" }.orEmpty()
        if (amount != null) add("Оценка по счёту: ${money(amount)} ($basis$observed), до налогов.")
        else if (estimate.amount == null && detail.match != Match.LIKELY) {
            val reason = when {
                estimate.basis != EstimateBasis.RETAIN && estimate.basis != EstimateBasis.HISTORICAL -> basis
                else -> "нет однозначной связи с сохранёнными операциями"
            }
            add("Сумма по счёту неизвестна: $reason.")
        }
    }

    private fun revisionLines(detail: DividendRevision): List<String> = buildList {
        val revision = detail.revision
        val kind = when (revision.kind) {
            RevisionKind.NEW -> "добавлена строка"
            RevisionKind.CHANGED -> "изменились условия"
            RevisionKind.CANCELLED -> "подтверждена отмена в расписании"
            RevisionKind.MISSING -> "больше нет в расписании, отмена не подтверждена"
            RevisionKind.CONFLICT -> "противоречивые условия или возможная замена"
        }
        add("• ${RuFormat.date(revision.day)} · ${safeText(detail.label)} · $kind · замечено ${time(revision.detected)}")
        if (revision.kind == RevisionKind.CHANGED) {
            (revision.previous as? DividendRow)?.let { add("Было: ${it.amount.perShare()} · ${termsLine(it)}") }
            (revision.current as? DividendRow)?.let { add("Стало: ${it.amount.perShare()} · ${termsLine(it)}") }
        }
    }

    private fun AccountCalendar.checkLines(kind: CorporateKind? = null, showFresh: Boolean): List<String> = coverage
        .filter { (key, state) -> (kind == null || key.kind == kind) && (showFresh || state != CorporateCoverage.FRESH) }
        .map { (key, state) ->
            val history = histories[key]
            val source = if (key.kind == CorporateKind.DIVIDEND) "дивиденды" else "отчёты"
            val status = when (state) {
                CorporateCoverage.UNCHECKED -> "ещё не проверено"
                CorporateCoverage.FAILED -> "проверка не удалась"
                CorporateCoverage.STALE -> "данные устарели"
                CorporateCoverage.PARTIAL -> "проверен не весь период"
                CorporateCoverage.AMBIGUOUS -> "противоречивые или неоднозначные данные"
                CorporateCoverage.EMPTY -> "в проверенном расписании за этот период нет записей"
                CorporateCoverage.FRESH -> "проверено"
            }
            val checked = history?.latest?.completedAt?.let { " · проверка ${time(it)}" }.orEmpty()
            val prior = history?.success?.completedAt?.takeIf { it != history.latest?.completedAt }
                ?.let { " · последняя успешная проверка ${time(it)}" }.orEmpty()
            "${safeText(account.label(key.uid))} · $source: $status$checked$prior."
        }

    private fun termsLine(row: DividendRow) = "Последний день покупки: ${dateField(row.lastBuy) { it <= row.day }} · " +
        "реестр: ${dateField(row.at)} · выплата по графику: ${dateField(row.payment) { it >= row.day }}"

    private fun dateField(at: Instant?, coherent: (LocalDate) -> Boolean = { true }): String {
        if (at == null) return "дата неизвестна"
        val day = at.atOffset(UTC).toLocalDate()
        val label = RuFormat.date(day)
        return when {
            at.providerDate() == null -> "дата неоднозначна (UTC: $label)"
            !coherent(day) -> "$label (не согласуется с датой реестра)"
            else -> label
        }
    }

    private fun Money?.perShare() = this?.let { "${money(it)} на акцию" } ?: "сумма на акцию неизвестна"
    private fun accountHeading(calendar: AccountCalendar) = "<b>${safeText(calendar.account.label.ifBlank { calendar.account.ref })}</b>"
    private fun time(at: Instant) = "${TIME.format(at)} МСК"
    private fun money(value: Money) = if (value.amount.precision() <= 100) RuFormat.money(value) else "сумма вне диапазона формата"
    private fun signedMoney(value: Money) =
        if (value.amount.precision() <= 100) RuFormat.signedMoney(value) else "сумма вне диапазона формата"

    private fun safeText(value: String): String {
        val limit = 160
        var end = minOf(value.length, limit)
        if (end < value.length && value[end - 1].isHighSurrogate()) end--
        val bounded = buildString {
            for (i in 0 until end) {
                val c = value[i]
                when {
                    c.isWhitespace() || c.isISOControl() || c.category == CharCategory.FORMAT -> append(' ')
                    c.isHighSurrogate() && (i + 1 == end || !value[i + 1].isLowSurrogate()) -> append('�')
                    c.isLowSurrogate() && (i == 0 || !value[i - 1].isHighSurrogate()) -> append('�')
                    else -> append(c)
                }
            }
            if (end < value.length) append('…')
        }.trim()
        return escapeHtml(bounded)
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}
