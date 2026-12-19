package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.port.CalendarSource
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages

class WeeklyCalendarTest {
    private val price = CalendarPost(4161, Instant.parse("2026-12-16T16:10:22Z"),
        "100,25% – ИПЦ с 8 по 14 декабря 2026 года Подробнее #ИПЦ_неделя")
    private val cancelled = CalendarPost(9641, Instant.parse("2026-12-09T14:55:18Z"),
        "О непроведении 16 и 23 декабря 2026 года аукционов по размещению ОФЗ " +
            "Минфин России информирует, что в связи с выполнением программ государственных заимствований " +
            "Российской Федерации на 2026 год аукционы по размещению ОФЗ 16 и 23 декабря 2026 года проводиться не будут. #ОФЗ")
    private var prices = listOf(price)
    private var auctions = listOf(cancelled)
    private val reads = mutableListOf<CalendarSource>()
    private val pages = object : ResearchPages {
        override fun rates(source: RateSource) = null
        override fun mirror(item: Headline) = null
        override fun calendarPosts(source: CalendarSource): List<CalendarPost> {
            reads += source
            return if (source == CalendarSource.ROSSTAT) prices else auctions
        }
    }

    private fun report(at: String, limit: Int = 2) =
        WeeklyCalendar().render(pages, Instant.parse(at), ResearchBudget(limit, 0))

    @Test
    fun `use the publication timestamp and the exact CPI week not the monthly figure`() {
        val early = report("2026-12-16T15:59:59Z")
        early shouldContain "19:00 МСК"
        early shouldContain "данные ожидаются"
        early shouldNotContain "100,25"
        val pending = report("2026-12-16T16:10:21Z")
        pending shouldContain "данные ожидаются"
        pending shouldNotContain "100,25"
        val actual = report("2026-12-16T16:10:22Z")
        actual shouldContain "100,25%"
        actual shouldContain "08.12.2026"
        actual shouldContain "14.12.2026"
        actual shouldContain "https://t.me/rosstat_official/4161"
        actual shouldNotContain "данные ожидаются"
        actual shouldContain "https://t.me/minfin/9641"
        actual shouldContain "отменены"
        val later = report("2026-12-19T13:00:00Z")
        later shouldContain "ИПЦ за неделю · 23.12.2026"
        later shouldContain "Аукционы ОФЗ · 23.12.2026 · отменены"
        later shouldContain "100,25%"
        report("2026-12-22T21:00:00Z") shouldNotContain "100,25%"
        report("2026-12-23T21:00:00Z") shouldNotContain "отменены"
    }

    @Test
    fun `reject invalid dates intervals ambiguous values and inconsistent cancellation dates`() {
        auctions = listOf(cancelled.copy(text = cancelled.text.replaceFirst("23 декабря", "24 декабря")))
        for (invalid in listOf(price.text.replace("8 по", "7 по"), price.text.replace("декабря", "ноября"),
            price.text.replace("неделя", "месяц"), price.text.replace("14 декабря", "32 декабря"),
            "Прогноз " + price.text, price.text.replace("100,25", "0,00"))) {
            prices = listOf(price.copy(text = invalid))
            val text = report("2026-12-16T16:30:00Z")
            text shouldContain "данные ожидаются"
            text shouldNotContain "отменены"
        }
        prices = listOf(price, price.copy(id = 7, text = price.text.replace("25%", "26%")))
        report("2026-12-16T16:30:00Z") shouldNotContain "100,25%"
    }

    @Test
    fun `custom schedule uses Moscow time and separates the release and auction dates`() {
        val schedule = WeeklyCalendar(DayOfWeek.THURSDAY, LocalTime.of(18, 30), DayOfWeek.FRIDAY)
        prices = emptyList()
        val at = Instant.parse("2026-12-17T15:30:00Z")
        val text = schedule.render(pages, at, ResearchBudget())
        text shouldContain "ИПЦ за неделю · 17.12.2026 · ориентир 18:30 МСК"
        text shouldContain "публикация пока не подтверждена"
        text shouldContain "Аукционы ОФЗ · 18.12.2026 · расписание не подтверждено"
    }

    @Test
    fun `budget counts each fixed page and missing evidence never implies an auction`() {
        val text = report("2026-12-19T13:00:00Z", 1)
        reads shouldBe listOf(CalendarSource.ROSSTAT)
        text shouldContain "расписание не подтверждено"
        text shouldNotContain "отменены"
        report("2026-12-19T13:00:00Z", 0) shouldNotContain "100,25%"
        reads.size shouldBe 1
    }
}
