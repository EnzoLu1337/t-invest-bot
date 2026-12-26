package ru.enzolu.invest.digest.render

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.portfolio.FinancialPeriod
import ru.enzolu.invest.analytics.portfolio.ResultGap
import ru.enzolu.invest.analytics.portfolio.SecurityResult
import ru.enzolu.invest.digest.analysis.IncomeAccount
import ru.enzolu.invest.digest.analysis.IncomeView
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** A page never reloads inputs. Navigation can only select a slice of this report. */
class IncomeReport(private val view: IncomeView) {
    private class Account(val source: IncomeAccount, from: LocalDate, through: LocalDate) {
        val name = safeText(source.label).ifBlank { "Счёт" }
        val coverage = source.coverage(from, through, suggest = true)
        val end = coverage.end
        val result = coverage.period
        val warning = coverage.warning
        fun recovered(period: FinancialPeriod) = period.openingAt in source.recovered || period.closingAt in source.recovered

        fun label(row: SecurityResult): String {
            val instrument = source.instruments[row.uid] ?: return "Бумага без названия"
            val ticker = safeText(instrument.ticker)
            return if (source.instruments.values.count { it.ticker == instrument.ticker } > 1)
                "$ticker · ${safeText(instrument.classCode)}" else ticker
        }
    }

    private val accounts = view.accounts.map { Account(it, view.from, view.through) }
    private val securities = accounts.flatMap { account -> account.result?.securities.orEmpty().map { account to it } }
    private val title = (if (view.allHistory) "За всю историю · " else "") + "${RuFormat.date(view.from)} – ${RuFormat.date(view.through)} · МСК"
    private val stamp = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)

    fun render(page: IncomePage, index: Int): IncomeText {
        if (accounts.isEmpty()) return IncomeText("<b>Доходы</b> · $title\nНет активных счетов в охвате отчёта.")
        val heading = when (page) {
            IncomePage.SUMMARY -> "Финансовый отчёт"
            IncomePage.GAPS -> "Пробелы в данных"
            IncomePage.SECURITIES -> "По бумагам"
            IncomePage.WINNERS -> "Прибыльные бумаги"
            IncomePage.LOSERS -> "Убыточные бумаги"
            IncomePage.DIVIDENDS -> "Дивиденды"
            IncomePage.COUPONS -> "Купоны"
            IncomePage.EXPENSES -> "Расходы"
            IncomePage.TAXES -> "Налоги"
            IncomePage.FEES -> "Комиссии и плата"
            IncomePage.DETAILS -> "Карточка бумаги"
            IncomePage.DAYS -> "По дням"
            IncomePage.MONTHS -> "По месяцам"
        }
        val lines = mutableListOf("<b>$heading</b> · $title")
        if (page != IncomePage.SUMMARY) accounts.filter { it.warning != null }.forEach { lines += "⚠ ${it.name}: ${it.warning}." }
        val details = mutableListOf<IncomeDetailButton>()
        val pages = when (page) {
            IncomePage.SUMMARY -> { lines += summary(); 1 }
            IncomePage.GAPS -> gaps(lines, index)
            IncomePage.TAXES, IncomePage.FEES, IncomePage.EXPENSES -> { lines += expenses(page); 1 }
            IncomePage.DIVIDENDS, IncomePage.COUPONS -> payouts(page, lines, index)
            IncomePage.MONTHS, IncomePage.DAYS -> dates(page, lines, index)
            else -> positions(page, lines, index, details)
        }
        return IncomeText(lines.joinToString("\n"), pages, details)
    }

    private fun gaps(lines: MutableList<String>, index: Int): Int {
        val rows = accounts.flatMap { account -> account.coverage.gaps.map { account to it } }
        if (rows.isEmpty()) lines += "Пробелов в расчёте за этот период нет."
        for ((account, gap) in rows.slicePage(index, 5)) {
            val dates = RuFormat.date(gap.date) + (gap.through?.let { " – ${RuFormat.date(it)}" } ?: "")
            val label = listOfNotNull(account.name, dates, gap.instrument?.let(::safeText)).joinToString(" · ")
            lines += "\n<b>$label</b>"
            lines += "${gap.measure} · ${gap.reason}. ${gap.action}."
        }
        return pages(rows.size, 5)
    }

    private fun summary() = buildList {
        for (account in accounts) {
            add("\n<b>${account.name}</b>")
            account.warning?.let { add("⚠ $it. Подробнее в разделе «Пробелы в данных».") }
            account.coverage.suggested?.let {
                add("Проверенный период для этого счёта · /income ${RuFormat.date(it.from)} ${RuFormat.date(it.through)}")
            }
            val result = account.result ?: continue
            if (account.recovered(result))
                add("Сравнение восстановлено по старым снимкам и операциям.")
            result.openingAt?.let { add("Цена на начало: снимок ${stamp.format(it)}") }
            result.closingAt?.let { add("Цена на конец: снимок ${stamp.format(it)}") }
            if (result.openingAt == null || result.closingAt == null) add("Без снимка: по доступным закрытиям Мосбиржи.")
            val first = account.source.history!!.firstDay
            if (first > view.from) add("История доступна с ${RuFormat.date(first)}.")
            if (result.cash.isEmpty()) add("Выплат и расходов в сохранённых операциях нет.")
            for (currency in result.currencies.sortedBy { it.code }) {
                val cash = result.cash[currency]
                if (cash != null) {
                    add("${currency.code}: дивиденды ${signed(cash.dividends)} · купоны ${signed(cash.coupons)}")
                    val funds = cash.rows.filter {
                        it.type == OperationType.DIVIDEND && account.source.instruments[it.instrumentUid]?.type == InstrumentType.ETF
                    }
                    if (funds.isNotEmpty()) add("Из них выплаты фондов: ${signed(funds.map { it.amount }.sum(currency))}")
                    add("Налоги с учётом возвратов: ${signed(cash.withheld + cash.refunded)}")
                    add("Комиссии и плата: ${signed(cash.fees)}")
                    add("<b>Выплаты после расходов: ${signed(cash.net)}</b>")
                }
                result.variationMargin[currency]?.let { add("Вариационная маржа · ${signed(it)}") }
                val group = result.securities.filter { it.currency == currency }
                if (group.isNotEmpty()) {
                    add(subtotal("Закрытые сделки (FIFO)", group.map { it.realized }, currency))
                    add(subtotal("Изменение переоценки", group.map { it.unrealizedChange }, currency))
                    val missing = group.filter { it.net == null }
                    if (missing.isNotEmpty()) {
                        add("Не рассчитано: ${missing.size} из ${group.size}. Причины: «По бумагам».")
                    }
                }
                addAll(result.incomeResults(currency, account.end == view.through))
            }
        }
        if (accounts.size > 1) {
            add("\n<b>Все счета</b>")
            val results = accounts.mapNotNull { it.result }
            for (currency in results.flatMap { it.currencies }.distinct().sortedBy { it.code }) {
                val relevant = results.filter { currency in it.currencies }
                val net = relevant.mapNotNull { it.cash[currency]?.net }
                val partial = accounts.any { it.warning != null }
                if (net.isNotEmpty()) add("Выплаты после расходов${if (partial) " (частично)" else ""}: ${signed(net.sum(currency))}")
                val totals = relevant.mapNotNull { it.total(currency) }
                add(if (partial || totals.size != relevant.size) "Итог: нет полной оценки (${currency.code})"
                    else "Итог: ${signed(totals.sum(currency))}")
            }
        }
        add("\nИтог по операциям = выплаты после расходов + закрытые сделки + изменение переоценки + вариационная маржа. Переводы не входят.")
        add("Расчёт по сохранённой истории. Начальный остаток до первой операции не подтверждён.")
    }

    private fun subtotal(label: String, amounts: List<Money?>, currency: CurrencyCode): String {
        val known = amounts.filterNotNull()
        if (known.isEmpty()) return "$label: нет данных"
        val scope = if (known.size == amounts.size) "" else " (частично)"
        return "$label$scope: ${signed(known.sum(currency))}"
    }

    private fun expenses(page: IncomePage) = buildList {
        for (account in accounts) {
            val result = account.result ?: continue
            add("\n<b>${account.name}</b>")
            if (result.cash.isEmpty()) add("Нет записей о расходах.")
            for ((currency, cash) in result.cash) {
                add(currency.code)
                if (page != IncomePage.FEES) {
                    add("Удержано: ${signed(cash.withheld)}")
                    add("Корректировки и возвраты: ${signed(cash.refunded)}")
                    for ((kind, entries) in cash.taxes.groupBy(::taxLabel)) add("• $kind: ${signed(entries.map { it.amount }.sum(currency))}")
                    add("Налоги с учётом возвратов: ${signed(cash.withheld + cash.refunded)}")
                }
                if (page != IncomePage.TAXES) {
                    add("Брокерские комиссии: ${signed(cash.broker)}")
                    add("Маржинальная плата: ${signed(cash.margin)}")
                    add("Обслуживание: ${signed(cash.service)}")
                    add("Комиссии и плата: ${signed(cash.fees)}")
                }
                if (page == IncomePage.EXPENSES) {
                    add("Всего: ${signed(cash.net - cash.payouts)}")
                    result.unassigned[currency]?.let { add("Без привязки к бумаге: ${signed(it.net - it.payouts)}") }
                }
            }
        }
        add("По датам операций. Удержания могут относиться к доходам других периодов.")
    }

    private fun taxLabel(op: Operation) = when {
        op.rawType.startsWith("OPERATION_TYPE_DIVIDEND_TAX") -> "Дивиденды"
        op.rawType.startsWith("OPERATION_TYPE_BOND_TAX") -> "Облигации"
        op.rawType.startsWith("OPERATION_TYPE_BENEFIT_TAX") -> "Материальная выгода"
        op.rawType.startsWith("OPERATION_TYPE_TAX_CORRECTION") -> "Коррекции"
        op.rawType.startsWith("OPERATION_TYPE_TAX_REPO") -> "РЕПО"
        else -> "Прочие налоги"
    }

    private fun payouts(page: IncomePage, lines: MutableList<String>, index: Int): Int {
        val type = if (page == IncomePage.DIVIDENDS) OperationType.DIVIDEND else OperationType.COUPON
        val rows = accounts.flatMap { account -> account.result?.cash.orEmpty().values.flatMap { cash ->
            cash.rows.filter { it.type == type }.map { account to it }
        } }.sortedByDescending { it.second.ts }
        if (rows.isEmpty()) lines += "Нет зачислений в сохранённых операциях."
        for ((account, entries) in rows.slicePage(index, 10)) {
            val instrument = account.source.instruments[entries.instrumentUid]
            val label = instrument?.let { safeText(it.ticker) + if (it.type == InstrumentType.ETF) " (фонд)" else "" }
                ?: "Бумага не определена"
            lines += "${RuFormat.date(entries.ts.moscowDate())} · ${account.name} · $label · ${signed(entries.amount)}"
        }
        lines += "Без вычета отдельных налоговых операций."
        return pages(rows.size, 10)
    }

    private fun positions(page: IncomePage, lines: MutableList<String>, index: Int, details: MutableList<IncomeDetailButton>): Int {
        val rows = when (page) {
            IncomePage.WINNERS -> securities.filter { it.first.end == view.through && it.second.gap == null &&
                (it.second.net?.amount?.signum() ?: 0) > 0 }
                .sortedWith(compareBy({ it.second.currency.code }, { -it.second.net!!.amount }))
            IncomePage.LOSERS -> securities.filter { it.first.end == view.through && it.second.gap == null && it.second.net?.isNegative() == true }
                .sortedWith(compareBy({ it.second.currency.code }, { it.second.net!!.amount }))
            else -> securities
        }
        val size = if (page == IncomePage.DETAILS) 1 else 8
        if (rows.isEmpty()) lines += "Нет подходящих бумаг в доступной истории."
        for ((account, row) in rows.slicePage(index, size)) {
            val instrument = account.source.instruments[row.uid]
            val header = "<b>${account.label(row)}</b> · ${account.name}"
            val total = if (account.end != view.through) "нет оценки за весь период"
                else row.net?.let(::signed) ?: "нет оценки: ${row.gap?.explain()}"
            if (page != IncomePage.DETAILS) {
                val number = details.size + 1
                val ticker = instrument?.ticker?.takeIf { it.length in 1..32 && it.none { c ->
                    c.isISOControl() || c.category == CharCategory.FORMAT || c.isWhitespace()
                } } ?: "Бумага"
                details += IncomeDetailButton("$number. $ticker", securities.indexOf(account to row))
                lines += "$number. $header · $total"
                if (row.cash.rows.isNotEmpty()) lines += "Выплаты ${signed(row.cash.payouts)} · расходы ${signed(row.cash.net - row.cash.payouts)}"
                continue
            }
            lines += header
            instrument?.let { lines += safeText(it.name) }
            row.quantity?.let { lines += "Количество на конец: ${RuFormat.quantity(it)}" }
            row.average?.let { lines += "Средняя стоимость остатка по FIFO: ${RuFormat.money(it)}" }
            row.price?.let { lines += "Цена на конец: ${RuFormat.money(it)}" }
            row.opening?.let { lines += "Стоимость на начало: ${RuFormat.money(it)}" }
            row.closing?.let { lines += "Стоимость на конец: ${RuFormat.money(it)}" }
            val cash = row.cash
            lines += "Дивиденды ${signed(cash.dividends)} · купоны ${signed(cash.coupons)}"
            lines += "Налоги ${signed(cash.withheld + cash.refunded)} · комиссии ${signed(cash.fees)}"
            lines += "Выплаты после налогов: ${signed(cash.net - cash.fees)}"
            lines += "Закрытые сделки (FIFO): ${row.realized?.let(::signed) ?: "нет данных"}"
            lines += "Изменение переоценки: ${row.unrealizedChange?.let(::signed) ?: "нет данных"}"
            lines += "<b>Итог: $total</b>"
            val net = row.net.takeIf { account.end == view.through }
            val basis = row.basis
            if (net != null && basis != null && basis.amount.signum() > 0) {
                lines += "К стоимости на начало и покупкам: ${RuFormat.performance(Ratio.of(net, basis))}"
            }
        }
        if (rows.slicePage(index, size).any { (account, _) -> account.result?.let(account::recovered) == true })
            lines += "Сравнение восстановлено по старым снимкам и операциям."
        lines += "Без общих расходов счёта. Налоги отнесены по бумаге, не к отдельным выплатам."
        if (page == IncomePage.WINNERS || page == IncomePage.LOSERS) lines += "Только бумаги с рассчитанным итогом, отдельно по валютам."
        return pages(rows.size, size)
    }

    private fun dates(page: IncomePage, lines: MutableList<String>, index: Int): Int {
        val daily = page == IncomePage.DAYS
        val dates = generateSequence(view.through) { day ->
            (if (daily) day else day.withDayOfMonth(1)).minusDays(1).takeIf { it >= view.from }
        }.toList()
        val size = if (daily) 7 else 6
        for (day in dates.slicePage(index, size)) {
            val from = if (daily) day else maxOf(view.from, day.withDayOfMonth(1))
            val label = if (daily) RuFormat.date(day) else YearMonth.from(day).format(DateTimeFormatter.ofPattern("MM.yyyy"))
            lines += "\n<b>$label</b>"
            for (account in accounts) {
                val history = account.source.history ?: continue
                if (account.end == null || account.end < from || history.firstDay > day) {
                    lines += "${account.name}: нет данных"
                    continue
                }
                val slice = history.period(from, minOf(day, account.end))
                val evidence = when {
                    account.recovered(slice) -> " · восстановлено по снимкам"
                    slice.closingAt != null -> " · снимок ${stamp.format(slice.closingAt)}"
                    else -> " · оценка по закрытиям"
                }
                slice.incomeWarning()?.let { lines += "⚠ $it" }
                lines += account.name + (slice.accountValue?.let { " · стоимость ${RuFormat.money(it)}" } ?: " · стоимость неизвестна") + evidence
                for (c in slice.currencies) {
                    val cash = slice.cash[c]
                    if (cash != null) lines += "Выплаты ${signed(cash.payouts)} · расходы ${signed(cash.net - cash.payouts)}"
                    slice.variationMargin[c]?.let { lines += "Вариационная маржа · ${signed(it)}" }
                    lines += slice.incomeResults(c, account.end >= day)
                }
            }
        }
        lines += "Историческая оценка по закрытиям и операциям, на дату снимка по данным брокера."
        return pages(dates.size, size)
    }

    private fun <T> List<T>.slicePage(index: Int, size: Int) = drop(index * size).take(size)
    private fun pages(count: Int, size: Int) = maxOf(1, (count + size - 1) / size)
    private fun FinancialPeriod.incomeResults(currency: CurrencyCode, wholeRange: Boolean) = buildList {
        val total = total(currency).takeIf { wholeRange }
        if (total != null) add("<b>Итог по операциям: ${signed(total)}</b>")
        else {
            add("По операциям нет полной оценки (${currency.code})")
            knownSubtotal(currency)?.let { add("Известная часть · ${signed(it)}") }
        }
        snapshotResult?.takeIf { it.currency == currency }?.let {
            add("<b>Результат по снимкам · ${signed(it)}</b>")
            add("${stamp.format(openingAt)} – ${stamp.format(closingAt)} МСК")
        }
        addAll(movementWarnings(currency))
    }

    private fun signed(value: Money) = RuFormat.signedMoney(value)
}

fun FinancialPeriod.incomeWarning(): String? = when {
    reconciliationMismatch -> "Результат по снимкам расходится с итогом по операциям"
    gap != null -> gap?.explain()
    !complete -> securities.firstNotNullOfOrNull { it.gap }?.explain() ?: "Не все позиции рассчитаны"
    else -> null
}

fun FinancialPeriod.movementWarnings(currency: CurrencyCode): List<String> =
    unresolved.filter { it.currency == currency }.map { item ->
        val label = item.label()
        val period = if (item.from == item.through) RuFormat.date(item.from)
            else "${RuFormat.date(item.from)} – ${RuFormat.date(item.through)}"
        "$label · ${item.count} · $period · ${currency.code}"
    }

fun ResultGap.explain() = when (this) {
    ResultGap.HISTORY -> "не удалось сверить историю позиции"
    ResultGap.QUOTE -> "нет цены, номинала или НКД на границе периода"
    ResultGap.QUOTE_MISSING -> "нет котировки, номинала или НКД на границе периода"
    ResultGap.QUOTE_STALE -> "последняя котировка старше допустимого окна"
    ResultGap.SNAPSHOT -> "сверка снимка не подтверждена"
    ResultGap.OPERATIONS -> "синхронизация операций не подтверждена"
    ResultGap.CASH_MISMATCH -> "остаток денег не сходится с операциями"
    ResultGap.INSTRUMENT -> "нет надёжных данных об инструменте"
    ResultGap.CURRENCY -> "разные валюты"
    ResultGap.ACTIONS -> "недоступны данные о преобразованиях"
    ResultGap.MOVEMENT -> "есть неразобранные операции"
}
