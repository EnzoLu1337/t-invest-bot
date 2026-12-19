package ru.enzolu.invest.digest.render

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.TemporalAdjusters.nextOrSame
import java.util.Locale
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.port.CalendarSource
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

/** A recurring slot is an expectation. Only dated publisher evidence can change its status. */
class WeeklyCalendar(
    private val cpiDay: DayOfWeek = DayOfWeek.WEDNESDAY,
    private val cpiTime: LocalTime = LocalTime.of(19, 0),
    private val auctionDay: DayOfWeek = DayOfWeek.WEDNESDAY,
) {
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

    private fun price(post: CalendarPost): String? {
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
        val period = "${RuFormat.date(start)}–${RuFormat.date(end)}"
        return """<a href="https://t.me/rosstat_official/${post.id}">Росстат</a> · ИПЦ $index% за $period"""
    }

    private fun cancelled(post: CalendarPost, target: LocalDate): Boolean {
        val (_, first, second, month) = cancellation.matchEntire(post.text)?.destructured ?: return false
        val start = parseCalendarDate("$first $month") ?: return false
        val end = if (second.isEmpty()) start else parseCalendarDate("$second $month") ?: return false
        return post.publishedAt.moscowDate() <= start && start <= end && (target == start || target == end)
    }

    internal fun render(
        pages: ResearchPages, at: Instant, budget: ResearchBudget, announcements: OfzAnnouncements? = null,
    ): String {
        val now = at.atZone(MOSCOW)
        val today = now.toLocalDate()
        val cpi = today.with(nextOrSame(cpiDay))
        val auction = today.with(nextOrSame(auctionDay))
        fun posts(source: CalendarSource) = runCatching {
            budget.query()?.page { pages.calendarPosts(source) }
        }.getOrNull().orEmpty().filter { it.id > 0 && it.publishedAt <= at }

        val actual = posts(CalendarSource.ROSSTAT)
            .filter { it.publishedAt.moscowDate() in cpi.minusDays(7)..today && (cpi != today || it.publishedAt.moscowDate() == today) }
            .mapNotNull(::price).singleOrNull()
        val minfin = posts(CalendarSource.MINFIN)
        val notices = minfin.filter { cancelled(it, auction) }
        return buildString {
            append("ИПЦ за неделю · ${RuFormat.date(cpi)} · ориентир $cpiTime МСК")
            if (cpi == today && actual == null) {
                append(" · данные ожидаются")
                if (now.toLocalTime() >= cpiTime) append(", публикация пока не подтверждена")
            }
            if (actual != null) append("\n$actual")
            append("\nАукционы ОФЗ · ${RuFormat.date(auction)} · ")
            val notice = notices.singleOrNull()
            val status = when {
                notice != null -> """отменены · <a href="https://t.me/minfin/${notice.id}">Минфин</a>"""
                notices.isEmpty() -> announcements?.check(auction, at, budget)
                else -> null
            }
            append(status ?: "расписание не подтверждено")
            OfzResults.render(minfin, today)?.let { append("\n$it") }
        }
    }
}

private val calendarDate = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
    .withResolverStyle(ResolverStyle.STRICT)

internal fun parseCalendarDate(raw: String): LocalDate? = runCatching { LocalDate.parse(raw, calendarDate) }.getOrNull()
