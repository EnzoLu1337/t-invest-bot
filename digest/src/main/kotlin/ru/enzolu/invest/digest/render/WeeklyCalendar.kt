package ru.enzolu.invest.digest.render

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.MonthDay
import java.util.Locale
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.MacroEvent
import ru.enzolu.invest.domain.port.MacroKind
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.port.CalendarSource
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** A recurring slot is an expectation. Only dated publisher evidence can change its status. */
class WeeklyCalendar(
    cpiDay: DayOfWeek = DayOfWeek.WEDNESDAY,
    private val cpiTime: LocalTime = LocalTime.of(19, 0),
    auctionDay: DayOfWeek = DayOfWeek.WEDNESDAY,
    cpiMoves: List<CalendarMove> = emptyList(),
    auctionMoves: List<CalendarMove> = emptyList(),
) {
    private val releases = WeeklySlot(cpiDay, cpiMoves)
    private val auctions = WeeklySlot(auctionDay, auctionMoves)
    // Fixed public holidays only. Exchange sessions do not determine Rosstat publication days.
    private val holidays = mapOf(
        MonthDay.of(2, 23) to "День защитника Отечества",
        MonthDay.of(3, 8) to "Международный женский день",
        MonthDay.of(5, 1) to "Праздник Весны и Труда",
        MonthDay.of(5, 9) to "День Победы",
        MonthDay.of(6, 12) to "День России",
        MonthDay.of(11, 4) to "День народного единства",
    )

    private val period = """(\d{1,2})(?: ([а-я]+))? по (\d{1,2}) ([а-я]+)(?: (\d{4}) года)?"""
    private val weekly = Regex(
        """(\d{1,3},\d{2})% [–\u2014-] (?:ИПЦ|индекс потребительских цен \(ИПЦ\)) с $period [^%#]*#ИПЦ_неделя"""
    )
    private val bulletin = Regex(
        """Росстат: ИПЦ в РФ с $period [–\u2014-] (\d{1,3},\d{2})% Подробные данные смотрите в МАХ\."""
    )
    private val cancellation = Regex(
        """О непроведении ((\d{1,2})(?: и (\d{1,2}))? ([а-я]+ (\d{4}))) года аукционов по размещению ОФЗ """ +
            """Минфин России информирует, что в связи с выполнением программ государственных заимствований """ +
            """Российской Федерации на \5 год аукционы по размещению ОФЗ \1 года проводиться не будут\. #ОФЗ"""
    )

    private fun price(post: CalendarPost): MacroEvent? {
        val lead = weekly.matchEntire(post.text)?.groupValues
        val values = lead ?: bulletin.matchEntire(post.text)?.groupValues ?: return null
        val index = if (lead != null) values[1] else values.last()
        val (first, startMonth, last, month, year) = values.drop(if (lead != null) 2 else 1)
        val published = post.publishedAt.moscowDate()
        // Resolve omitted years only inside the short release window, including New Year.
        val end = (1L..5L).map { published.minusDays(it) }.singleOrNull { candidate ->
            val endYear = year.ifEmpty { candidate.year.toString() }
            parseCalendarDate("$last $month $endYear") == candidate
        } ?: return null
        val start = end.minusDays(6)
        if (parseCalendarDate("$first ${startMonth.ifEmpty { month }} ${start.year}") != start) return null
        if (index.replace(',', '.').toBigDecimal().signum() <= 0) return null
        return MacroEvent(MacroKind.CPI, post.id, post.publishedAt, end, index)
    }

    private fun cancellations(post: CalendarPost): List<MacroEvent> {
        val (_, first, second, month) = cancellation.matchEntire(post.text)?.destructured ?: return emptyList()
        val start = parseCalendarDate("$first $month") ?: return emptyList()
        val dates = mutableListOf(start)
        if (second.isNotEmpty()) dates += parseCalendarDate("$second $month")?.takeIf { it > start } ?: return emptyList()
        if (post.publishedAt.moscowDate() > start) return emptyList()
        return dates.map { MacroEvent(MacroKind.CANCELLED, post.id, post.publishedAt, it) }
    }

    private fun CalendarMove.label() = RuFormat.date(to) +
        if (from != to) " · перенос с ${RuFormat.date(from)} по настройкам" else ""

    internal fun render(
        pages: ResearchPages, at: Instant, budget: ResearchBudget, announcements: OfzAnnouncements? = null,
        observe: (List<MacroEvent>) -> Unit = {},
    ): String {
        val now = at.atZone(MOSCOW)
        val today = now.toLocalDate()
        val release = releases.next(today)
        val slot = auctions.next(today)
        val cpi = release.to
        val auction = slot.to
        fun posts(source: CalendarSource) = runCatching {
            budget.query()?.page { pages.calendarPosts(source) }
        }.getOrNull().orEmpty().filter { it.id > 0 && it.publishedAt <= at }

        val prices = posts(CalendarSource.ROSSTAT).mapNotNull(::price)
            .groupBy { it.day }.values.mapNotNull { it.singleOrNull() }
        val actual = prices.filter {
            val published = it.publishedAt.moscowDate()
            published >= today.minusDays(6) && (cpi != today || published == today)
        }.maxByOrNull { it.day }
        val minfin = posts(CalendarSource.MINFIN)
        val cancellations = minfin.flatMap(::cancellations).groupBy { it.day }
        val notices = cancellations[auction].orEmpty()
        val facts = (prices + cancellations.values.mapNotNull { it.singleOrNull() }).toMutableList()
        val closed = !MarketCalendar.isTradingDay(auction)
        val holiday = when {
            cpi.monthValue == 1 && cpi.dayOfMonth <= 8 -> "новогодние каникулы"
            else -> holidays[MonthDay.from(cpi)]
        }
        val status = when {
            notices.size == 1 -> notices.single().publication()
            notices.isNotEmpty() -> null
            closed -> "нет основной сессии · дата аукциона не подтверждена"
            else -> announcements?.check(auction, at, budget) { facts += it }
        }
        if (facts.isNotEmpty()) observe(facts)
        return buildString {
            append("ИПЦ за неделю · ${release.label()}")
            if (holiday != null && (actual == null || cpi != today)) {
                append(" · праздник: $holiday · дата публикации не подтверждена")
            } else {
                append(" · ориентир $cpiTime МСК")
                if (cpi == today && actual == null) {
                    append(" · данные ожидаются")
                    if (now.toLocalTime() >= cpiTime) append(", публикация пока не подтверждена")
                }
            }
            if (actual != null) append("\n${actual.publication()} · пост от ${RuFormat.date(actual.publishedAt.moscowDate())}")
            append("\nАукционы ОФЗ · ${slot.label()} · ")
            append(status ?: "расписание не подтверждено")
            OfzResults.render(minfin, today)?.let { append("\n$it") }
        }
    }
}

private val calendarDate = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
    .withResolverStyle(ResolverStyle.STRICT)

internal fun parseCalendarDate(raw: String): LocalDate? = runCatching { LocalDate.parse(raw, calendarDate) }.getOrNull()
