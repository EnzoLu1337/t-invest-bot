package ru.enzolu.invest.telegram

import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.LinkedHashMap
import java.util.UUID
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.render.IncomePage
import ru.enzolu.invest.digest.render.IncomeText
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

fun interface IncomePages {
    fun render(page: IncomePage, index: Int): IncomeText
}

class CorporateCommand(
    val income: ((LocalDate?, LocalDate) -> IncomePages)? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val refreshDividends: (() -> String)? = null,
    private val runPage: (CalendarPage) -> String,
) {
    private val incomeNavigation = income?.let { IncomeNavigation(it, clock) }

    fun run(command: String, args: String): String {
        if (args.isNotBlank()) return "Команда $command не принимает аргументы."
        val page = CalendarPage.valueOf(command.removePrefix("/").uppercase())
        if (page == CalendarPage.DIVIDENDS && refreshDividends != null) return refreshDividends()
        return runPage(page)
    }

    fun storedDividends(): String = runPage(CalendarPage.DIVIDENDS)

    fun runIncome(args: String): Reply? = incomeNavigation?.run(args)

    fun incomeCallback(data: String): (() -> Reply?)? = incomeNavigation?.callback(data)
}

private class IncomeNavigation(
    private val reportFor: (LocalDate?, LocalDate) -> IncomePages,
    private val clock: Clock,
) {
    private data class Report(val pages: IncomePages, val expires: java.time.Instant)
    private sealed interface Target {
        val reportId: String?
        data class View(override val reportId: String, val page: IncomePage, val index: Int) : Target
        data class Period(override val reportId: String, val from: LocalDate?, val to: LocalDate) : Target
        data class PeriodMenu(override val reportId: String, val page: IncomePage, val index: Int, val show: Boolean) : Target
        data class Usage(override val reportId: String) : Target
    }
    private data class Callback(val target: Target, val expires: java.time.Instant)

    private val reports = LinkedHashMap<String, Report>()
    private val callbacks = LinkedHashMap<String, Callback>()
    private val today: LocalDate get() = clock.instant().atZone(MOSCOW).toLocalDate()

    fun run(args: String): Reply {
        if (args.isBlank()) return open(LocalDate.of(today.year, 1, 1), today)
        val match = CUSTOM_RANGE.matchEntire(args) ?: return Reply(USAGE)
        val from = parseDate(match.groupValues[1]) ?: return Reply(USAGE)
        val to = parseDate(match.groupValues[2]) ?: return Reply(USAGE)
        if (from.isBefore(EARLIEST_DATE) || to.isAfter(today) || from.isAfter(to)) return Reply(USAGE)
        return open(from, to)
    }

    fun callback(data: String): (() -> Reply?)? {
        if (!CALLBACK.matches(data)) return null
        prune()
        val token = data.removePrefix(CALLBACK_PREFIX)
        val callback = callbacks[token] ?: return null
        if (!valid(callback.target.reportId)) {
            callbacks.remove(token)
            return null
        }
        return { perform(callback.target) }
    }

    private fun perform(target: Target): Reply? {
        if (!valid(target.reportId)) return null
        return when (target) {
            is Target.View -> render(target.reportId, target.page, target.index)
            is Target.Period -> open(target.from, target.to)
            is Target.PeriodMenu -> render(target.reportId, target.page, target.index, showPeriods = target.show)
            is Target.Usage -> Reply(USAGE)
        }
    }

    private fun open(from: LocalDate?, to: LocalDate): Reply {
        prune()
        val pages = reportFor(from, to)
        val id = UUID.randomUUID().toString().replace("-", "")
        reports[id] = Report(pages, clock.instant().plus(REPORT_TTL))
        while (reports.size > MAX_REPORTS) {
            val oldest = reports.keys.first()
            reports.remove(oldest)
            callbacks.entries.removeIf { it.value.target.reportId == oldest }
        }
        return render(id, IncomePage.SUMMARY, 0) ?: error("New income report expired")
    }

    private fun render(reportId: String, page: IncomePage, requestedIndex: Int, showPeriods: Boolean = false): Reply? {
        val report = reports[reportId] ?: return null
        if (clock.instant() >= report.expires) {
            removeReport(reportId)
            return null
        }
        val text = report.pages.render(page, requestedIndex)
        val count = text.pages.coerceAtLeast(1)
        val index = requestedIndex.coerceIn(0, count - 1)
        val content = if (index == requestedIndex) text else report.pages.render(page, index)
        val buttons = Buttons(reportId)
        val rows = buildList {
            if (count > 1) add(buildList {
                if (index > 0) add(buttons.button("← Ранее", Target.View(reportId, page, index - 1)))
                if (index < count - 1) add(buttons.button("Далее →", Target.View(reportId, page, index + 1)))
            })
            addAll(content.details.chunked(2).map { row -> row.map { item ->
                buttons.button(item.label, Target.View(reportId, IncomePage.DETAILS, item.index))
            } })
            if (page != IncomePage.SUMMARY) {
                add(listOf(buttons.button("Итоги", Target.View(reportId, IncomePage.SUMMARY, 0))))
            }
            if (page == IncomePage.TAXES || page == IncomePage.FEES) {
                add(listOf(buttons.button("Расходы", Target.View(reportId, IncomePage.EXPENSES, 0))))
            }
            val viewButtons = when (page) {
                IncomePage.SUMMARY -> listOf(
                    IncomePage.SECURITIES to "По бумагам",
                    IncomePage.WINNERS to "Прибыльные",
                    IncomePage.LOSERS to "Убыточные",
                    IncomePage.DETAILS to "Детализация",
                    IncomePage.DIVIDENDS to "Дивиденды",
                    IncomePage.COUPONS to "Купоны",
                    IncomePage.MONTHS to "По месяцам",
                    IncomePage.DAYS to "По дням",
                    IncomePage.EXPENSES to "Расходы",
                    IncomePage.GAPS to "Пробелы в данных",
                )
                IncomePage.EXPENSES -> listOf(IncomePage.TAXES to "Налоги", IncomePage.FEES to "Комиссии")
                IncomePage.DETAILS -> listOf(IncomePage.SECURITIES to "По бумагам")
                else -> emptyList()
            }
            addAll(viewButtons.chunked(2).map { row -> row.map { (view, label) ->
                buttons.button(label, Target.View(reportId, view, 0))
            } })
            if (page == IncomePage.SUMMARY) {
                add(listOf(buttons.button(if (showPeriods) "Скрыть периоды" else "Период", Target.PeriodMenu(reportId, page, index, !showPeriods))))
            }
            if (showPeriods) {
                addAll(periods().chunked(2).map { row -> row.map { (label, from, to) ->
                    buttons.button(label, Target.Period(reportId, from, to))
                } })
                add(listOf(buttons.button("Свои даты", Target.Usage(reportId))))
            }
        }.filter { it.isNotEmpty() }
        val pageHeader = if (count > 1) "Страница ${index + 1} из $count\n" else ""
        return Reply(pageHeader + content.html, Markup.Inline(rows))
    }

    private fun periods(): List<Triple<String, LocalDate?, LocalDate>> {
        val now = today
        val previousMonth = YearMonth.from(now).minusMonths(1)
        return listOf(
            Triple("С начала года", LocalDate.of(now.year, 1, 1), now),
            Triple("За ${now.year - 1} год", LocalDate.of(now.year - 1, 1, 1), LocalDate.of(now.year - 1, 12, 31)),
            Triple("Этот месяц", now.withDayOfMonth(1), now),
            Triple("Прошлый месяц", previousMonth.atDay(1), previousMonth.atEndOfMonth()),
            Triple("За 30 дней", now.minusDays(29), now),
            Triple("За 90 дней", now.minusDays(89), now),
            Triple("Вся история", null, now),
        )
    }

    private fun valid(reportId: String?): Boolean {
        if (reportId == null) return true
        val report = reports[reportId] ?: return false
        if (clock.instant() < report.expires) return true
        removeReport(reportId)
        return false
    }

    private fun prune() {
        val now = clock.instant()
        reports.entries.removeIf { it.value.expires <= now }
        callbacks.entries.removeIf { it.value.expires <= now || !reports.containsKey(it.value.target.reportId) }
    }

    private fun removeReport(id: String) {
        reports.remove(id)
        callbacks.entries.removeIf { it.value.target.reportId == id }
    }

    private inner class Buttons(private val reportId: String) {
        fun button(label: String, target: Target): Button {
            val token = UUID.randomUUID().toString().replace("-", "")
            callbacks[token] = Callback(target, checkNotNull(reports[reportId]).expires)
            while (callbacks.size > MAX_CALLBACKS) callbacks.remove(callbacks.keys.first())
            return Button(label, CALLBACK_PREFIX + token)
        }
    }

    private fun parseDate(value: String): LocalDate? = try {
        LocalDate.parse(value, DATE_FORMAT)
    } catch (_: RuntimeException) {
        null
    }

    private companion object {
        val MOSCOW: ZoneId = ZoneId.of("Europe/Moscow")
        val EARLIEST_DATE: LocalDate = LocalDate.of(1970, 1, 1)
        val DATE_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT)
        val CUSTOM_RANGE = Regex("(\\d{2}\\.\\d{2}\\.\\d{4}) (\\d{2}\\.\\d{2}\\.\\d{4})")
        const val CALLBACK_PREFIX = "i1:"
        val CALLBACK = Regex("i1:[0-9a-f]{32}")
        val REPORT_TTL = java.time.Duration.ofMinutes(30)
        const val MAX_REPORTS = 20
        const val MAX_CALLBACKS = 640
        const val USAGE = "Использование: /income ДД.ММ.ГГГГ ДД.ММ.ГГГГ"
    }
}
