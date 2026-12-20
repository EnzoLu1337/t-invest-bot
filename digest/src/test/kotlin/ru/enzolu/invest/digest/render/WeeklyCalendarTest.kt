package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.BidWindow
import ru.enzolu.invest.domain.port.CalendarPost
import ru.enzolu.invest.domain.port.CalendarSource
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.MacroCalendar
import ru.enzolu.invest.domain.port.MacroEvent
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.OfzAuction
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ResearchPages

class WeeklyCalendarTest {
    private val notice = Headline(106814,
        "О проведении 09 декабря 2026 года аукционов по размещению ОФЗ выпуска № 29030RMFS и выпуска № 29032RMFS",
        Instant.parse("2026-12-08T14:49:50Z"))
    private var feed = NewsPage(listOf(notice), false)
    private var listings = 0
    private var details = 0
    private var verified = true
    private var bids = emptyMap<String, BidWindow>()
    private var expectedDate = LocalDate.parse("2026-12-09")
    private var expectedIssues = setOf("29030", "29032")
    private val exchange = object : NewsSource {
        override fun headlines() = feed.also { listings++ }
        override fun ofzAuction(expected: Headline, date: LocalDate, issues: Set<String>): OfzAuction? {
            details++
            expected shouldBe feed.items.single()
            date shouldBe expectedDate
            issues shouldBe expectedIssues
            return if (verified) OfzAuction(bids) else null
        }
    }

    private fun command(at: Instant = notice.publishedAt) =
        ResearchCommand({ emptyList() }, pages = pages, clock = Clock.fixed(at, ZoneOffset.UTC), source = exchange)

    private val price = CalendarPost(4161, Instant.parse("2026-12-16T16:10:22Z"),
        "100,25% – ИПЦ с 8 по 14 декабря 2026 года Подробнее #ИПЦ_неделя")
    private val cancelled = CalendarPost(9641, Instant.parse("2026-12-09T14:55:18Z"),
        "О непроведении 16 и 23 декабря 2026 года аукционов по размещению ОФЗ " +
            "Минфин России информирует, что в связи с выполнением программ государственных заимствований " +
            "Российской Федерации на 2026 год аукционы по размещению ОФЗ 16 и 23 декабря 2026 года проводиться не будут. #ОФЗ")
    private fun result(id: Long, time: String) = CalendarPost(id, Instant.parse(time),
        checkNotNull(javaClass.getResource("/calendar/minfin-$id.txt")).readText().trim())
    private val floating = result(9642, "2026-12-09T16:57:34Z")
    private val fixed = result(9542, "2026-11-25T15:24:20Z")
    private val mixed = result(9602, "2026-12-02T16:02:12Z")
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
    fun `single auction with a compact number sign needs exactly one verified issue`() {
        val single = Headline(104876, "О проведении 07 октября 2026 года аукциона по размещению ОФЗ выпуска №26252RMFS",
            Instant.parse("2026-10-06T13:27:59Z"))
        feed = NewsPage(listOf(single), false)
        expectedDate = LocalDate.parse("2026-10-07")
        expectedIssues = setOf("26252")
        bids = mapOf("26252" to BidWindow(LocalTime.NOON, LocalTime.of(12, 30)))
        val response = command(single.publishedAt).macro()
        response shouldContain "Сбор заявок на бирже · 26252 12:00–12:30"
        response shouldContain "Аукционы ОФЗ · 07.10.2026 · объявлен один выпуск · 26252"
        response shouldContain "https://www.moex.com/n104876"
        details shouldBe 1
        verified = false
        command(single.publishedAt).macro() shouldContain "расписание не подтверждено"
        feed = NewsPage(listOf(single.copy(title = single.title.replace("аукциона ", "аукционов "))), false)
        command(single.publishedAt).macro() shouldContain "расписание не подтверждено"
        details shouldBe 2
    }

    @Test
    fun `singular auction wording can name two issues in the same notice`() {
        val pair = Headline(105076,
            "О проведении 14 октября 2026 года аукциона по размещению ОФЗ выпуска №26245RMFS и выпуска №26251RMFS",
            Instant.parse("2026-10-13T13:11:39Z"))
        feed = NewsPage(listOf(pair), false)
        expectedDate = LocalDate.parse("2026-10-14")
        expectedIssues = setOf("26245", "26251")
        bids = mapOf(
            "26245" to BidWindow(LocalTime.of(14, 30), LocalTime.of(15, 0)),
            "26251" to BidWindow(LocalTime.NOON, LocalTime.of(12, 30)),
        )
        val response = command(pair.publishedAt).macro()
        response shouldContain "14.10.2026 · объявлены · 26245 и 26251"
        response shouldContain "Сбор заявок на бирже · 26251 12:00–12:30 · 26245 14:30–15:00"
        details shouldBe 1
        bids = bids - "26251"
        val partial = command(pair.publishedAt).macro()
        partial shouldContain "объявлены · 26245 и 26251"
        partial shouldNotContain "Сбор заявок"
    }

    @Test
    fun `direct macro checks ISS identity and deferred macro reuses feed and verified outcome`() {
        val direct = command().macro()
        direct shouldContain "Аукционы ОФЗ · 09.12.2026 · объявлены"
        direct shouldContain "29030 и 29032"
        direct shouldContain "https://www.moex.com/n106814"
        listings shouldBe 1
        details shouldBe 1
        val review = checkNotNull(command().report().macroReview)
        listings shouldBe 2
        details shouldBe 1
        review.value shouldContain "29030 и 29032"
        verified = false
        review.value shouldContain "29030 и 29032"
        listings shouldBe 2
        details shouldBe 2
        command().macro() shouldContain "расписание не подтверждено"
        details shouldBe 3
    }

    @Test
    fun `ambiguous future stale and unrelated announcements cannot trigger an article lookup`() {
        auctions = emptyList()
        val unknown = "расписание не подтверждено"
        command(notice.publishedAt.minusSeconds(1)).macro() shouldContain unknown
        command(Instant.parse("2026-12-09T21:00:00Z")).macro() shouldContain unknown
        for (invalid in listOf(
            feed.copy(partial = true), NewsPage(listOf(notice, notice.copy(id = 9)), false),
            NewsPage(listOf(notice.copy(title = notice.title.replace("29032", "29030"))), false),
            NewsPage(listOf(notice.copy(title = notice.title + " <other>")), false),
            NewsPage(listOf(notice.copy(title = notice.title.replace("09 декабря", "10 декабря"))), false),
        )) {
            feed = invalid
            command().macro() shouldContain unknown
        }
        details shouldBe 0
    }

    @Test
    fun `skip unnecessary reads before publication window and when event articles already took priority`() {
        command(Instant.parse("2026-12-07T10:00:00Z")).macro() shouldContain "расписание не подтверждено"
        val target = LocalDate.parse("2026-12-09")
        val reserved = listOf(notice.copy(id = 3), notice.copy(id = 4))
        OfzAnnouncements(exchange, reserved).check(target, notice.publishedAt, ResearchBudget()) shouldBe null
        listings shouldBe 0
        details shouldBe 0
    }

    @Test
    fun `explicit cancellation prevents a new lookup and tight budget cannot verify an issue`() {
        command(Instant.parse("2026-12-15T12:00:00Z")).macro() shouldContain "отменены"
        listings shouldBe 0
        auctions = listOf(cancelled.copy(publishedAt = notice.publishedAt,
            text = cancelled.text.replace("16 и 23 декабря", "9 декабря")))
        command().macro() shouldContain "отменены"
        listings shouldBe 0
        auctions = emptyList()
        val review = command().report(ResearchBudget(7, 0)).macroReview
        checkNotNull(review).value shouldNotContain "объявлены"
        listings shouldBe 1
        details shouldBe 0
    }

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
    fun `past auction results stay separate from the next cancellation with one page read`() {
        auctions = listOf(mixed, cancelled, floating, fixed)
        val html = report("2026-12-19T13:00:00Z")
        html shouldContain "23.12.2026 · отменены"
        html shouldContain "https://t.me/minfin/9642"
        html shouldContain "Итоги размещения ОФЗ · публикация 09.12.2026"
        html shouldContain "ОФЗ-ПК 29030 · 500,000 млрд ₽ по номиналу · цена 93,4485%"
        html shouldContain "ОФЗ-ПК 29032 · 999,219 млрд ₽ по номиналу · цена 92,4014%"
        html shouldNotContain "доходность"
        html shouldNotContain "475,353"
        html shouldNotContain "26218"
        reads shouldBe listOf(CalendarSource.ROSSTAT, CalendarSource.MINFIN)
        report("2026-12-19T13:00:00Z", 1) shouldNotContain "29030"
        report("2026-12-23T21:00:00Z") shouldNotContain "29030"
    }

    @Test
    fun `cutoff selects one release with fixed yields and separates an unsuccessful auction`() {
        auctions = listOf(floating, mixed, fixed)
        val earlier = report("2026-12-02T16:02:11Z")
        earlier shouldContain "ОФЗ-ПД 26239 · 75,173 млрд ₽ по номиналу · цена 72,3010% · доходность 16,05%"
        earlier shouldContain "доходность 16,77%"
        earlier shouldNotContain "26218"
        val actual = report("2026-12-02T16:02:12Z")
        actual shouldContain "ОФЗ-ПД 26218 · 73,604 млрд ₽ по номиналу · цена 76,8173% · доходность 16,13%"
        actual shouldContain "ОФЗ-ИН 52006 · аукцион не состоялся"
        actual shouldNotContain "26239"
        actual shouldNotContain "29030"
    }

    @Test
    fun `conflicting or malformed recent releases never fall back to older amounts`() {
        val at = "2026-12-10T12:00:00Z"
        auctions = listOf(floating, floating.copy(id = 123), mixed)
        report(at) shouldNotContain "Итоги размещения"
        for (invalid in listOf(
            floating.text.replace("29030", "29032"), floating.text.replaceFirst("29030", "29031"),
            floating.text.replace("500,000 млрд", "500,000 млн"), floating.text.replace("93,4485", "0,0000"),
            floating.text.replace("29 октября", "31 февраля"), floating.text.replace("2037", "2020"),
            floating.text.replace("два выпуска", "выпуск"), floating.text.replace("#ОФЗ", "опровержение #ОФЗ"),
        )) {
            auctions = listOf(floating.copy(text = invalid), mixed)
            report(at) shouldNotContain "Итоги размещения"
        }
        auctions = listOf(mixed.copy(text = mixed.text.replace("2 декабря", "1 декабря")))
        report(at) shouldNotContain "52006"
    }

    @Test
    fun `additional placements retain their own units and only explicit issue ids`() {
        val named = result(9501, "2026-11-18T16:20:10Z")
        val unnamed = result(9472, "2026-11-11T17:05:08Z")
        auctions = listOf(named, unnamed)
        val earlier = report("2026-11-12T12:00:00Z")
        earlier shouldContain "Допразмещение · 23 183,584 млн ₽"
        earlier shouldNotContain "24 515,498"
        val current = report("2026-11-19T12:00:00Z")
        current shouldContain "ОФЗ-ПД 26253 · 42,947 млрд ₽"
        current shouldContain "Допразмещение ОФЗ-ПД 26253 · 2 877,000 млн ₽"
        for (invalid in listOf(
            named.text.replace("26253RMFS:", "26233RMFS:"), named.text.replace("18 ноября", "17 ноября"),
            named.text.replace("2 877,000", "2 788,000"), named.text.replace("2 877,000 млн", "2 877,000 млрд"),
            named.text.replace("67 231,523", "1 231,523"), named.text.replace("73,742", "73,743"),
        )) {
            auctions = listOf(named.copy(text = invalid))
            report("2026-11-19T12:00:00Z") shouldNotContain "Итоги размещения"
        }
    }

    @Test
    fun `weekly CPI recognizes exact seven day periods across months and years`() {
        prices = listOf(CalendarPost(4066, Instant.parse("2026-11-07T05:01:01Z"),
            "Росстат: ИПЦ в РФ с 27 октября по 2 ноября \u2014 99,96% Подробные данные смотрите в МАХ."))
        report("2026-11-07T05:01:01Z") shouldContain "ИПЦ 99,96% за 27.10.2026–02.11.2026"
        prices = listOf(CalendarPost(4135, Instant.parse("2026-12-02T16:06:52Z"),
            "100,19% – индекс потребительских цен (ИПЦ) с 24 по 30 ноября Получи МАХимум статистики #ИПЦ_неделя"))
        report("2026-12-02T16:06:52Z") shouldContain "ИПЦ 100,19% за 24.11.2026–30.11.2026"
        val jan = CalendarPost(1, Instant.parse("2027-01-06T16:00:00Z"),
            "100,25% – ИПЦ с 29 декабря по 4 января 2027 года Подробнее #ИПЦ_неделя")
        prices = listOf(jan)
        report("2027-01-06T16:00:00Z") shouldContain "29.12.2026–04.01.2027"
        for (bad in listOf("29 ноября", "28 декабря", "29", "32 декабря")) {
            prices = listOf(jan.copy(text = jan.text.replace("29 декабря", bad)))
            report("2027-01-06T16:00:00Z") shouldNotContain "100,25"
        }
    }

    @Test
    fun `direct macro stores both cancellation dates and weekly CPI while history never refreshes sources`() {
        val records = mutableSetOf<MacroEvent>()
        var fail = false
        val archive = object : MacroCalendar {
            override fun record(events: List<MacroEvent>) {
                if (fail) error("private")
                records.addAll(events)
            }
            override fun recent(through: Instant): List<MacroEvent> {
                if (fail) error("private")
                return records.toList()
            }
        }
        val command = ResearchCommand({ error("holdings") }, pages = pages, archive = archive,
            clock = Clock.fixed(price.publishedAt, ZoneOffset.UTC), source = exchange)
        command.macroHistory() shouldContain "Публикаций пока нет"
        command.macro()
        records.size shouldBe 3
        val history = command.macroHistory()
        history shouldContain "16.12.2026 · отменены"
        history shouldContain "23.12.2026 · отменены"
        history shouldContain "ИПЦ 100,25%"
        reads.size shouldBe 2
        fail = true
        command.macro() shouldContain "ИПЦ 100,25%"
        command.macroHistory() shouldBe "История календаря недоступна."
    }

    @Test
    fun `holiday dates never imply an auction or an overdue CPI release`() {
        val day = report("2026-11-04T17:00:00Z")
        day shouldContain "04.11.2026 · праздник: День народного единства"
        day shouldContain "04.11.2026 · нет основной сессии"
        day shouldNotContain "данные ожидаются"
        day shouldNotContain "05.11.2026"
        prices = listOf(CalendarPost(4066, Instant.parse("2026-11-07T05:01:01Z"),
            "Росстат: ИПЦ в РФ с 27 октября по 2 ноября — 99,96% Подробные данные смотрите в МАХ."))
        val actual = report("2026-11-07T05:01:01Z")
        actual shouldContain "пост от 07.11.2026"
        actual shouldContain "ИПЦ 99,96%"
        prices = emptyList()
        report("2027-01-06T16:00:00Z") shouldContain "праздник: новогодние каникулы"
    }

    @Test
    fun `a later CPI slot and earlier auction survive the nominal day and roll over independently`() {
        val nominal = LocalDate.parse("2026-11-04")
        val schedule = WeeklyCalendar(
            cpiMoves = listOf(CalendarMove(nominal, nominal.plusDays(2))),
            auctionMoves = listOf(CalendarMove(nominal, nominal.minusDays(1))),
        )
        fun view(day: String) = schedule.render(pages, Instant.parse(day + "T12:00:00Z"), ResearchBudget())
        val early = view("2026-11-03")
        early shouldContain "Аукционы ОФЗ · 03.11.2026 · перенос с 04.11.2026"
        early shouldContain "расписание не подтверждено"
        view("2026-11-04") shouldContain "Аукционы ОФЗ · 11.11.2026"
        view("2026-11-05") shouldContain "ИПЦ за неделю · 06.11.2026 · перенос с 04.11.2026"
        view("2026-11-06") shouldContain "данные ожидаются"
        view("2026-11-07") shouldContain "ИПЦ за неделю · 11.11.2026"
    }

    @Test
    fun `shifts cannot duplicate skip or reorder weekly slots`() {
        val wed = LocalDate.parse("2026-11-04")
        val later = CalendarMove(wed, wed.plusDays(4))
        for (invalid in listOf(
            listOf(later, later), listOf(CalendarMove(wed, wed.plusWeeks(1))),
            listOf(CalendarMove(wed.plusDays(1), wed)),
            listOf(later, CalendarMove(wed.plusWeeks(1), wed.plusDays(3))),
        )) io.kotest.assertions.throwables.shouldThrow<IllegalArgumentException> { WeeklyCalendar(cpiMoves = invalid) }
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
