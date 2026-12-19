package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.WatchCommand
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.analysis.ResearchEvents
import ru.enzolu.invest.domain.port.ResearchHistory
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.digest.analysis.PriceMove
import ru.enzolu.invest.digest.analysis.PriceScan
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.Watchlist
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.DividendIssuer
import ru.enzolu.invest.domain.port.ListedStatement
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.StatementKind
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class ResearchCommandTest {
    private val now = Instant.parse("2026-12-01T22:00:00Z")
    private val share = Instrument(InstrumentUid("one"), "f", "SBER", "TQBR", "RU0009029540",
        InstrumentType.SHARE, "<bank>", null, 10, CurrencyCode.RUB, null, emptySet(), null, now)
    private val rub = Money.of("100", CurrencyCode.RUB)
    private fun account(i: Instrument) = AccountSync(
        Account(1, "secret", AccountKind.REAL, "A&B", true),
        PortfolioSnapshot(1, LocalDate.parse("2026-12-02"), now, rub, rub,
            listOf(Position(i.uid, "2".toBigDecimal(), rub, null, null, null, null))),
        ConsistencyReport(emptyList(), true), mapOf(i.uid to i), 0,
    )

    private fun detail(quote: String, accounts: List<AccountSync> = listOf(account(share)), watch: WatchCommand? = null): String {
        val source = object : NewsSource {
            override fun headlines() = error("no extra requests")
            override fun article(expected: Headline) = Publication(quote, now)
        }
        return ResearchCommand({ accounts }, watch, source = source).detail(Headline(1, "Объявление", now))
    }

    private fun restriction(day: String, code: String = "SBER") =
        "Для ценной бумаги $code Банк с торгового дня $day в ходе Основной торговой сессии применяется следующее ограничение: +10%."

    private val fixed = java.time.Clock.fixed(now, java.time.ZoneOffset.UTC)
    private val bond = share.copy(uid = InstrumentUid("bond"), ticker = "BOND1", isin = null,
        type = InstrumentType.BOND, classCode = "TQCB", nominal = rub)
    private val today = LocalDate.parse("2026-12-02")

    @Test
    fun `rotation uses ten Moscow sessions and only resolvable positive holdings once across accounts`() {
        val other = share.copy(uid = InstrumentUid("other"), ticker = "DUPL", isin = null)
        val duplicate = other.copy(uid = InstrumentUid("duplicate"))
        val cash = other.copy(uid = InstrumentUid("currency"), type = InstrumentType.CURRENCY, ticker = "RUB")
        val short = account(bond).let { sync ->
            sync.copy(snapshot = sync.snapshot.copy(positions = listOf(
                sync.snapshot.positions.single().copy(quantity = "-1".toBigDecimal()))))
        }
        var previous = LocalDate.parse("2026-11-19")
        var requests = 0
        val command = ResearchCommand({ listOf(account(share), account(share), account(other), account(duplicate), account(cash), short) },
            clock = fixed, history = ResearchHistory { ids, through ->
                ids shouldBe setOf(share.uid)
                through shouldBe today
                mapOf(share.uid to previous)
            }) {
            requests++
            NewsPage(emptyList(), false)
        }
        command.events() shouldContain "Нет событий для поиска"
        previous = LocalDate.parse("2026-11-18")
        command.events().split("SBER · плановая проверка заголовков").size shouldBe 2
        requests shouldBe 1
    }

    @Test
    fun `unseen holdings go first and only recent unambiguous headlines match rotation`() {
        val command = ResearchCommand({ listOf(account(share), account(bond)) }, clock = fixed,
            history = ResearchHistory { _, _ -> mapOf(share.uid to today.minusDays(30)) },
            cbr = CbrEvents { NewsPage(listOf(
                Headline(31, "SBER вне окна", now.minusSeconds(3 * 86400)),
                Headline(32, "BOND1 выпуск", now), Headline(33, "SBER завтра", now.plusSeconds(5))), false) }
        ) { NewsPage(emptyList(), false) }
        val html = command.events()
        (html.indexOf("BOND1") in 0 until html.indexOf("SBER")) shouldBe true
        html shouldContain "BOND1 выпуск"
        html shouldNotContain "завтра"
        html shouldNotContain "вне окна"
    }

    @Test
    fun `event scan uses fresh unique bond schedules and skips feeds when no event qualifies`() {
        var schedule = BondSchedule("BOND1", CurrencyCode.RUB, emptyList(),
            listOf(Amortization(today.plusDays(15), 100.toBigDecimal(), true)),
            listOf(Offer(today.plusDays(14), null, null)), now)
        var requests = 0
        val command = ResearchCommand({ listOf(account(bond), account(bond)) }, clock = fixed,
            events = ResearchEvents({ keys -> keys.toSet() shouldBe setOf("BOND1"); listOf(schedule) })) {
            requests++
            NewsPage(emptyList(), false)
        }
        val html = command.events()
        html shouldContain "BOND1"
        html shouldContain "оферта"
        html shouldContain "16.12.2026"
        html shouldNotContain "17.12.2026"
        html.split("оферта").size shouldBe 2
        for (at in listOf(now.minusSeconds(7 * 86400), now.plusSeconds(1))) {
            schedule = schedule.copy(fetchedAt = at)
            command.events() shouldContain "Нет событий для поиска"
        }
        requests shouldBe 1
    }

    @Test
    fun `event review verifies only two distinct recent on-topic articles even across refresh failures`() {
        val stock = share.copy(shareType = ShareType.COMMON)
        val report = CorporateKey(stock.uid, CorporateKind.REPORT)
        val dividend = CorporateKey(stock.uid, CorporateKind.DIVIDEND)
        val window = EventWindow(today.minusDays(14), today.plusDays(90))
        fun row(days: Long) = ReportRow(today.plusDays(days).atStartOfDay(java.time.ZoneOffset.UTC).toInstant(), 2026, 3, "Quarter")
        val payout = DividendRow(row(10).at, rub)
        val history = mapOf(
            report to listOf(CorporateCheck(report, window, now, now, listOf(row(-2), row(-1), row(5), row(6)))),
            dividend to listOf(CorporateCheck(dividend, window, now.minusSeconds(3600), now.minusSeconds(3600), listOf(payout)),
                CorporateCheck(dividend, window, now, now, listOf(payout.copy(amount = Money.of("120", CurrencyCode.RUB))))),
        )
        val fetches = mutableListOf<Int>()
        var feeds = 0
        val source = object : NewsSource {
            override fun headlines(): NewsPage {
                feeds++
                return NewsPage(listOf(Headline(1, "SBER общее собрание", now), Headline(2, "SBERX дивиденды", now),
                    Headline(3, "SBER дивиденды", now.minusSeconds(3 * 86400)), Headline(4, "SBER дивиденды", now),
                    Headline(5, "SBER отчётность", now), Headline(6, "BOND1 оферта", now)), false)
            }
            override fun article(expected: Headline): Publication {
                fetches += expected.id
                if (fetches.size == 1) error("private")
                return Publication("<текст>", now)
            }
        }
        val schedule = BondSchedule("BOND1", CurrencyCode.RUB, emptyList(), emptyList(),
            listOf(Offer(today.plusDays(1), null, null)), now)
        val command = ResearchCommand({ listOf(account(stock), account(bond)) }, clock = fixed, source = source,
            events = ResearchEvents({ listOf(schedule) }, { keys, at ->
                keys shouldBe history.keys
                at shouldBe now
                history
            }))
        val result = command.events()
        feeds shouldBe 1
        fetches.toSet().size shouldBe 2
        fetches.size shouldBe 2
        fetches shouldBe listOf(5, 6)
        result shouldContain "изменение дивидендов"
        result shouldContain "реестр 12.12.2026"
        result shouldContain "01.12.2026"
        result shouldContain "07.12.2026"
        result shouldNotContain "30.11.2026"
        result shouldNotContain "08.12.2026"
        result shouldContain "Не удалось сверить"
        result shouldContain "&lt;текст&gt;"
        result shouldNotContain "private"
        result shouldNotContain "общее собрание"
        result shouldNotContain "SBERX"
    }

    private val x5 = share.copy(ticker = "X5", isin = "RU000A108X38", shareType = ShareType.COMMON)
    private val record = LocalDate.parse("2026-12-11")
    private val cash = DividendRow(Instant.parse("2026-12-11T00:00:00Z"), Money.of("204", CurrencyCode.RUB))
    private val requests = mutableListOf<DividendIssuer>()

    private fun dividendReview(
        stock: Instrument = x5,
        rows: List<DividendRow> = listOf(cash),
        lookup: () -> Map<LocalDate, Money>,
    ): ResearchCommand {
        val window = EventWindow(today.minusDays(14), today.plusDays(90))
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun issuerDividends(issuer: DividendIssuer): Map<LocalDate, Money> {
                requests += issuer
                return lookup()
            }
        }
        val events = ResearchEvents({ emptyList() }, { keys, _ -> keys.associateWith { key ->
            val payouts = rows.filter { key.kind == CorporateKind.DIVIDEND }
            val old = now.minusSeconds(3600)
            listOf(CorporateCheck(key, window, old, old, payouts.map { DividendRow(it.at, rub) }),
                CorporateCheck(key, window, now, now, payouts))
        } })
        return ResearchCommand({ listOf(account(stock)) }, clock = fixed, pages = pages, events = events) {
            error("feed unavailable")
        }
    }

    @Test
    fun `Lukoil ordinary share resolves by both ticker and ISIN`() {
        val stock = x5.copy(ticker = "LKOH", isin = "RU0009024277")
        val reply = dividendReview(stock) { mapOf(record to Money.of("204", CurrencyCode.RUB)) }.events()
        reply shouldContain "https://lukoil.ru/InvestorAndShareholderCenter/Securities/Dividends"
        reply shouldContain "Сумма на акцию совпала"
    }

    private val scheduled = ReportRow(Instant.parse("2026-12-02T00:00:00Z"), 2026, 3, "PERIOD_TYPE_QUARTER")

    private fun reportReview(stock: Instrument, rows: List<ReportRow>, pages: ResearchPages): ResearchCommand {
        val window = EventWindow(today.minusDays(14), today.plusDays(90))
        val events = ResearchEvents({ emptyList() }, { keys, _ -> keys.associateWith { key ->
            listOf(CorporateCheck(key, window, now, now, if (key.kind == CorporateKind.REPORT) rows else emptyList()))
        } })
        return ResearchCommand({ listOf(account(stock)) }, clock = fixed, pages = pages, events = events) {
            error("feed unavailable")
        }
    }

    @Test
    fun `financial calendar keeps period and date and points to the issuer even without a verified listing`() {
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
        }
        val reply = reportReview(x5, listOf(scheduled), pages).events()
        reply shouldContain "отчёт по графику 02.12.2026"
        reply shouldContain "3 кв. 2026"
        reply shouldContain "https://www.x5.ru/ru/investors/financial-statements/"
        reply shouldContain "Публикация не подтверждена"
    }

    @Test
    fun `statement matches date and cumulative end month without inferring accounting standard`() {
        val calls = mutableListOf<ReportIssuer>()
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun statements(issuer: ReportIssuer): List<ListedStatement> {
                calls += issuer
                return listOf(ListedStatement(2026, 9, today, StatementKind.RAS),
                    ListedStatement(2026, 6, today, StatementKind.IFRS),
                    ListedStatement(2025, 9, today, StatementKind.IFRS),
                    ListedStatement(2026, 9, today.plusDays(1), StatementKind.IFRS))
            }
        }
        val tomorrow = scheduled.copy(at = scheduled.at.plusSeconds(86400))
        val review = reportReview(x5, listOf(scheduled, tomorrow), pages).report().eventReview!!
        calls.size shouldBe 0
        review.value shouldContain "РСБУ за 9 мес. 2026"
        review.value shouldContain "03.12.2026"
        review.value shouldContain "Публикация не подтверждена"
        review.value shouldNotContain "МСФО"
        calls shouldBe listOf(ReportIssuer.X5)
        reportReview(x5.copy(isin = "RU000A0JRKT8"), listOf(scheduled), pages).events() shouldNotContain "РСБУ"
        reportReview(x5, listOf(scheduled.copy(period = "PERIOD_TYPE_UNSPECIFIED")), pages).events() shouldNotContain "РСБУ"
        calls.size shouldBe 1
    }

    @Test
    fun `only a matching annual listing points to the historical figures`() {
        val stock = x5.copy(ticker = "PHOR", isin = "RU000A0JRKT8")
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun statements(issuer: ReportIssuer) = listOf(ListedStatement(2025, 12, today, StatementKind.CONSOLIDATED))
        }
        val row = scheduled.copy(year = 2025, period = "PERIOD_TYPE_ANNUAL", number = 1)
        reportReview(stock, listOf(row), pages).events() shouldContain "/news financials PHOR"
        reportReview(stock, listOf(row.copy(year = 2026)), pages).events() shouldNotContain "/news financials"
        reportReview(stock, listOf(row.copy(period = "PERIOD_TYPE_QUARTER", number = 4)), pages)
            .events() shouldNotContain "/news financials"
        reportReview(x5, listOf(row), pages).events() shouldNotContain "/news financials"
    }

    @Test
    fun `dated statement requires exact day and failed reads are cached without disclosing details`() {
        val stock = x5.copy(ticker = "PHOR", isin = "RU000A0JRKT8")
        var count = 0
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = null
            override fun statements(issuer: ReportIssuer): List<ListedStatement> {
                count++
                if (count == 1) throw java.io.IOException("private failure")
                return listOf(ListedStatement(2026, 9, today.minusDays(1), StatementKind.CONSOLIDATED))
            }
        }
        val reply = reportReview(stock, listOf(scheduled, scheduled.copy(at = scheduled.at.minusSeconds(86400))), pages).events()
        reply shouldContain "https://www.phosagro.ru/investors/reports_and_results/"
        reply shouldContain "Публикация не подтверждена"
        reply shouldNotContain "private failure"
        count shouldBe 1
        reportReview(stock, listOf(scheduled), pages).events() shouldContain "Публикация не подтверждена"
        count shouldBe 2
    }

    @Test
    fun `issuer review uses record date and one lookup for several changes and repeated button presses`() {
        val later = cash.copy(at = cash.at.plusSeconds(86400))
        val review = dividendReview(rows = listOf(cash, later)) {
            mapOf(today to rub, record to Money.of("204.00", CurrencyCode.RUB), record.plusDays(1) to rub)
        }.report().eventReview!!
        requests.size shouldBe 0
        review.value shouldContain "реестр 11.12.2026"
        review.value shouldContain "реестр 12.12.2026"
        review.value shouldContain "Сумма на акцию совпала"
        review.value shouldContain "Суммы на акцию расходятся"
        review.value shouldContain "204 ₽"
        review.value shouldContain "100 ₽"
        review.value shouldContain "https://www.x5.ru/ru/investors/dividends/"
        requests shouldBe listOf(DividendIssuer.X5)
    }

    @Test
    fun `issuer failures and missing record dates do not prove cancellation or agreement`() {
        val stock = x5.copy(ticker = "PHOR", isin = "RU000A0JRKT8")
        val missing = dividendReview(stock) { mapOf(today to rub) }.events()
        missing shouldContain "https://www.phosagro.ru/investors/dividends/"
        missing shouldContain "Не удалось сверить"
        missing shouldNotContain "отмен"
        val failed = dividendReview(rows = listOf(cash, cash.copy(at = cash.at.plusSeconds(86400)))) {
            throw java.io.IOException("private failure")
        }.events()
        failed shouldContain "Не удалось сверить"
        failed shouldNotContain "private failure"
        requests shouldBe listOf(DividendIssuer.PHOR, DividendIssuer.X5)
    }

    @Test
    fun `unrelated shares unsupported terms and cancellations skip issuer requests`() {
        for (stock in listOf(x5.copy(isin = null), x5.copy(isin = "RU000A0JRKT8"), x5.copy(ticker = "OTHER"),
            x5.copy(shareType = ShareType.PREFERRED))) {
            dividendReview(stock) { emptyMap() }.events() shouldNotContain "https://www.x5.ru"
        }
        for (row in listOf(cash.copy(amount = null), cash.copy(amount = Money.of("204", CurrencyCode.USD)),
            cash.copy(type = "Return of Capital"), cash.copy(amount = Money.of("0", CurrencyCode.RUB)))) {
            dividendReview(rows = listOf(row)) { emptyMap() }.events() shouldNotContain "Сумма на акцию совпала"
        }
        val cancelled = dividendReview(rows = listOf(cash.copy(type = "Cancelled", amount = null))) { emptyMap() }.events()
        cancelled shouldContain "отмена дивидендов"
        requests.size shouldBe 0
    }

    @Test
    fun `review keeps snapshot identity for restrictions and excludes future and ambiguous titles`() {
        var reads = 0
        val schedule = BondSchedule("BOND1", CurrencyCode.RUB, emptyList(),
            listOf(Amortization(today, 100.toBigDecimal(), true)), emptyList(), now)
        val source = object : NewsSource {
            override fun headlines() = NewsPage(listOf(Headline(1, "BOND1 погашение", now.plusSeconds(5)),
                Headline(2, "BOND1 погашение", now)), false)
            override fun article(expected: Headline): Publication {
                expected.id shouldBe 2
                return Publication(restriction("02.12.2026", "BOND1"), now)
            }
        }
        val command = ResearchCommand({
            if (++reads == 1) listOf(account(bond)) else listOf(account(bond), account(share.copy(ticker = "BOND1")))
        }, clock = fixed, source = source, events = ResearchEvents({ listOf(schedule) }))
        val review = command.report().eventReview!!.value
        review shouldContain "В портфеле · BOND1"
        reads shouldBe 1
        command.events() shouldContain "совпадений нет"
    }

    @Test
    fun `failed feed preserves amortization without claiming a completed search`() {
        val schedule = BondSchedule("BOND1", CurrencyCode.RUB, emptyList(),
            listOf(Amortization(today, 10.toBigDecimal(), false)), emptyList(), now)
        val command = ResearchCommand({ listOf(account(bond)) }, clock = fixed,
            events = ResearchEvents({ listOf(schedule) })) { error("private") }
        val result = command.events()
        result shouldContain "амортизация"
        result shouldContain "Лента Мосбиржи недоступна"
        result shouldNotContain "совпадений нет"
        result shouldNotContain "private"
    }

    @Test
    fun `stale reports and unconfirmed dividend changes do not trigger research`() {
        val stock = share.copy(shareType = ShareType.COMMON)
        val window = EventWindow(today.minusDays(1), today.plusDays(10))
        val at = today.atStartOfDay(java.time.ZoneOffset.UTC).toInstant()
        val old = now.minusSeconds(36 * 3600)
        val command = ResearchCommand({ listOf(account(stock)) }, clock = fixed,
            events = ResearchEvents({ error("no bonds") }, { keys, _ -> keys.associateWith { key ->
                when (key.kind) {
                    CorporateKind.REPORT -> listOf(CorporateCheck(key, window, old, old, listOf(ReportRow(at, 2026, 2, "Quarter"))))
                    CorporateKind.DIVIDEND -> listOf(CorporateCheck(key, window, old, old, listOf(DividendRow(at, rub))),
                        CorporateCheck(key, window, now, now, emptyList()))
                }
            } })) { error("no feeds") }
        command.events() shouldContain "Нет событий для поиска"
    }

    @Test
    fun `news promotes recent market topics without a portfolio or extra calls`() {
        var reads = 0
        val filler = (1..3).map { Headline(it, "Объявление $it", now) }
        val command = ResearchCommand({ emptyList() }, clock = fixed, cbr = CbrEvents {
            reads++
            NewsPage(filler + Headline(4, "Геополитические риски", now), false)
        }) {
            reads++
            NewsPage(filler + listOf(
                Headline(4, "Санкции <рынок>", now.minusSeconds(3600)),
                Headline(5, "Рынок акций", now.plusSeconds(1)),
                Headline(6, "Федеральный бюджет", Instant.parse("2026-11-29T20:59:59Z")),
                Headline(7, "Бюджетный комитет эмитента", now),
                Headline(8, "Антисанкционный фонд", now),
                Headline(9, "Федеральный бюджет", Instant.parse("2026-11-29T21:00:00Z")),
            ), false)
        }
        val report = command.report()
        report.items.map { it.id } shouldBe listOf(4, 9, 1)
        report.html shouldContain "Санкции &lt;рынок&gt;</a> · Санкции"
        report.html shouldContain "Федеральный бюджет</a> · Бюджет"
        report.html shouldContain "Геополитические риски</a> · Геополитика"
        report.html shouldContain "Обзор рынка"
        reads shouldBe 2
    }

    @Test
    fun `event titles outrank generic issuer mentions in both feeds and keep the original snapshot`() {
        val filler = (1..4).map { Headline(it, "BOND1 сообщение $it", now) }
        val page = NewsPage(filler + Headline(5, "BOND1 оферта", now), false)
        val schedule = BondSchedule("BOND1", CurrencyCode.RUB, emptyList(), emptyList(),
            listOf(Offer(today.plusDays(1), null, null)), now)
        val articles = mutableListOf<Int>()
        val command = ResearchCommand({ listOf(account(bond)) }, clock = fixed,
            events = ResearchEvents({ listOf(schedule) }), cbr = CbrEvents { page },
            source = object : NewsSource {
                override fun headlines() = page
                override fun article(expected: Headline): Publication {
                    articles += expected.id
                    return Publication("Сообщение", now)
                }
            })
        val report = command.report()
        report.items.map { it.id } shouldBe listOf(5, 1, 2, 3)
        articles.size shouldBe 0
        val review = report.eventReview!!.value
        review shouldContain "press/event/?id=5"
        review shouldContain "публикация 1"
        articles shouldBe listOf(5)
    }

    @Test
    fun `both review buttons share two article slots in priority order even on failure`() {
        val isin = "RU0009029540"
        val stocks = listOf(share.copy(isin = null), share.copy(uid = InstrumentUid("two"), ticker = "BBBB", isin = null))
        val scan = PriceScan(today, 2, 2, stocks.map { PriceMove(it.uid, it.ticker, "TQBR", Ratio.ofPercent("4")) })
        val prior = IssueRating("НКР", "A+.ru", today.minusDays(7), "TBND", "NW")
        val ratings = IssueRatingHistory { _, _ -> mapOf(isin to listOf(
            RatingCheck(isin, now, listOf(prior.copy(grade = "A.ru", action = "DG", published = today))),
            RatingCheck(isin, now.minusSeconds(86400), listOf(prior)),
        )) }
        val articles = mutableListOf<Int>()
        val command = ResearchCommand({ (stocks + bond.copy(isin = isin)).map(::account) }, clock = fixed,
            moves = { _, _ -> scan }, events = ResearchEvents({ emptyList() }, ratings = ratings),
            source = object : NewsSource {
                override fun headlines() = NewsPage(listOf(Headline(1, "SBER", now), Headline(2, "BBBB", now),
                    Headline(3, "Рейтинг BOND1", now)), false)
                override fun article(expected: Headline): Publication? {
                    articles += expected.id
                    return null
                }
            })
        for (movementFirst in listOf(true, false)) {
            articles.clear()
            val report = command.report()
            val movement = requireNotNull(report.movementReview)
            val events = requireNotNull(report.eventReview)
            articles.size shouldBe 0
            if (movementFirst) movement.value
            events.value shouldContain "понижение рейтинга"
            movement.value shouldContain "Не удалось сверить"
            articles.sorted() shouldBe listOf(1, 3)
        }
    }

    @Test
    fun `moves promote same session headlines without assigning causality or promoting old mentions`() {
        val end = LocalDate.parse("2026-12-01")
        val scan = PriceScan(end, 1, 1, listOf(PriceMove(share.uid, "SBER", "TQBR", Ratio("0.04".toBigDecimal()))))
        val command = ResearchCommand({ listOf(account(share)) }, moves = { _, _ -> scan }) {
            NewsPage(listOf(Headline(1, "SBER", now), Headline(2, "SBER", now.minusSeconds(86400)),
                Headline(3, "SBER", now.minusSeconds(6 * 86400))), false)
        }
        val report = command.report()
        report.items.map { it.id } shouldBe listOf(2, 1, 3)
        report.html shouldContain "01.12.2026"
        report.html shouldContain "+4,00 %"
        report.html.split("За день движения").size shouldBe 2
        report.html shouldContain "Причина движения не установлена"
    }

    @Test
    fun `CBR event links require unique codes and use the original movement snapshot`() {
        var reads = 0
        var feeds = 0
        val scan = PriceScan(today, 1, 1, listOf(PriceMove(share.uid, "SBER", "TQBR", Ratio.ofPercent("4"))))
        val command = ResearchCommand({
            if (++reads == 1) listOf(account(share)) else listOf(account(share), account(bond.copy(ticker = "SBER")))
        }, clock = fixed, moves = { _, _ -> scan }, cbr = CbrEvents {
            feeds++
            NewsPage(listOf(Headline(1, "SBERP", now), Headline(2, "SBER", now.minusSeconds(86400)),
                Headline(3, "SBER", now.minusSeconds(5))), false)
        }) { NewsPage(emptyList(), false) }
        val report = command.report()
        report.items shouldBe emptyList()
        report.movementReview shouldBe null
        val review = report.eventReview!!.value
        review shouldContain "press/event/?id=3"
        review shouldNotContain "press/event/?id=2"
        reads shouldBe 1
        feeds shouldBe 1
        command.events() shouldContain "совпадений нет"
        feeds shouldBe 2
    }

    @Test
    fun `failed local scan keeps both feeds available without exposing exceptions`() {
        val events = CbrEvents { NewsPage(listOf(Headline(1, "Обзор", now)), false) }
        val command = ResearchCommand({ listOf(account(share)) }, cbr = events, moves = { _, _ -> error("private") }) {
            NewsPage(listOf(Headline(2, "SBER", now)), false)
        }
        val report = command.report()
        report.html shouldContain "Не удалось проверить движения цен"
        report.html shouldContain "Обзор"
        report.html shouldNotContain "private"
        report.items.single().id shouldBe 2
    }

    @Test
    fun `issuer name matches use stored MOEX ids and CBR stays readable during MOEX outage`() {
        val events = CbrEvents {
            NewsPage(listOf(Headline(1, "Сбербанк-АСТ", now), Headline(2, "Обзор", now),
                Headline(3, "Сбербанк & <проект>", now.minusSeconds(1))), false)
        }
        val command = ResearchCommand({ listOf(account(share)) }, cbr = events, issuers = { mapOf("SBER" to "484") }) {
            error("secret")
        }
        val report = command.report()
        report.items shouldBe emptyList()
        report.html shouldContain "Мосбиржи недоступна"
        report.html shouldContain "Банк России"
        report.html shouldContain "https://www.cbr.ru/press/event/?id=3"
        report.html shouldContain "Сбербанк &amp; &lt;проект&gt;"
        report.html shouldContain "По названию · SBER"
        report.html shouldNotContain "secret"
        report.html shouldNotContain "Выберите номер"
        report.html.split("По названию").size shouldBe 2
    }

    @Test
    fun `CBR failure preserves MOEX numbering and ticker by itself does not prove issuer name`() {
        val command = ResearchCommand({ listOf(account(share)) }, cbr = CbrEvents { error("secret") }) {
            NewsPage(listOf(Headline(1, "Сбербанк", now), Headline(2, "SBER", now)), false)
        }
        val report = command.report()
        report.items.map { it.id } shouldBe listOf(2, 1)
        report.html shouldContain "Лента Банка России недоступна"
        report.html shouldNotContain "По названию"
        report.html shouldNotContain "secret"
    }

    @Test
    fun `MOEX mirror comparison distinguishes identical evidence missing mirror and conflict`() {
        val item = Headline(123, "Тема", now)
        val quote = restriction("02.12.2026").replace("+10%.", "+10% от расчетной цены.")
        var web: String? = quote
        val pages = object : ResearchPages {
            override fun rates(source: RateSource) = null
            override fun mirror(item: Headline) = web?.let { FetchedPage("https://www.moex.com/n123", it, now) }
        }
        val source = object : NewsSource {
            override fun headlines() = error("unused")
            override fun article(expected: Headline) = Publication(quote, now)
        }
        val command = ResearchCommand({ emptyList() }, pages = pages, source = source,
            clock = java.time.Clock.fixed(now, java.time.ZoneOffset.UTC))
        command.detail(item) shouldContain "Цитата совпадает"
        command.detail(item) shouldContain "Числовое доказательство: подтверждено"
        web = quote.replace("+10%", "+15%")
        val conflict = command.detail(item)
        conflict shouldContain "Расхождение"
        conflict shouldContain "+15%"
        conflict shouldNotContain "Лимит основной сессии"
        conflict shouldContain "Числовое доказательство: спорное"
        for (different in listOf(quote.replace("SBER", "GAZP"), quote.replace("02.12", "03.12"),
            quote.replace("от расчетной цены", "от другой цены"), "Доходность 12%.")) {
            web = different
            val unrelated = command.detail(item)
            unrelated shouldContain "Расхождение"
            unrelated shouldNotContain "Числовое доказательство: подтверждено"
            unrelated shouldNotContain "Числовое доказательство: спорное"
        }
        web = null
        command.detail(item) shouldContain "Сверено только с ISS"
    }

    @Test
    fun `restriction limit requires one explicit signed percentage with its reference price`() {
        val prefix = restriction("02.12.2026").substringBefore("+10%")
        val label = "Лимит основной сессии"
        detail(prefix + "+10% от расчетной цены. Подробнее") shouldContain "$label +10% от расчётной цены"
        detail(prefix + "+7,5 % от расчётной цены.") shouldContain "$label +7,5% от расчётной цены"
        for (tail in listOf("+10%.", "10% от расчетной цены.", "+10% от цены закрытия.",
            "+10% от расчетной цены. +5% от расчетной цены.", "+0% от расчетной цены.", "+10% от расчетной цен")) {
            detail(prefix + tail) shouldNotContain label
        }
    }

    @Test
    fun `listing decision date is distinct from the first scheduled trading date`() {
        val quote = "В соответствии с Правилами листинга ПАО Московская Биржа Председателем Правления " +
            "01.12.2026 приняты следующие решения: 1. Определить: 03.12.2026 как дату начала торгов " +
            "в процессе обращения следующих ценных бумаг Наименование ценной бумаги облигации"
        val text = detail(quote)
        text shouldContain "Начало торгов в процессе обращения"
        text shouldContain "Дата решения 01.12.2026"
        text shouldContain "Дата начала 03.12.2026 · впереди"
        text shouldNotContain "В портфеле ·"
        for (invalid in listOf(quote.replace("01.12", "31.11"), quote.replace("03.12", "30.11"),
            quote.replace("Определить", "Не определять"), quote + " 04.12.2026")) {
            detail(invalid) shouldContain "Дата события не установлена"
        }
    }

    @Test
    fun `verified trading restrictions distinguish old effective dates from new publication and match exact holdings`() {
        val text = detail(restriction("28.11.2026"))
        text shouldContain "Ограничение торгов"
        text shouldContain "Дата начала 28.11.2026"
        text shouldContain "ранее трёхдневного окна"
        text shouldContain "В портфеле · SBER"
        text shouldNotContain "secret"
        detail(restriction("02.12.2026", "RU0009029540")) shouldContain "В портфеле · SBER"
        detail(restriction("02.12.2026", "SBERP")) shouldNotContain "В портфеле ·"
        val duplicate = account(share.copy(uid = InstrumentUid("another")))
        detail(restriction("02.12.2026"), listOf(account(share), duplicate)) shouldContain "Код неоднозначен"
    }

    @Test
    fun `event dates require known affirmative wording and unambiguous valid evidence`() {
        val text = detail("18 декабря 2026 года Московская биржа начинает расчет и публикацию новой группы индексов.")
        text shouldContain "Начало расчёта индексов"
        text shouldContain "Дата начала 18.12.2026 · впереди"
        detail("С 02.12.2026 решением НКО НКЦ (АО) устанавливаются следующие риск-параметры на Фондовом рынке:") shouldContain
            "Дата начала 02.12.2026 · сегодня"
        for (quote in listOf(restriction("31.11.2026"), restriction("02.12.2026") + " До 03.12.2026.",
            restriction("02.12.2026").replace("применяется", "не применяется"), "Опубликовано 02.12.2026.")) {
            detail(quote) shouldContain "Дата события не установлена"
        }
    }

    @Test
    fun `watch changes require explicit lookup while ideas and headlines work offline from broker`() {
        val items = mutableMapOf<InstrumentUid, Watched>()
        val store = object : Watchlist {
            override fun entries() = items.values.toList()
            override fun add(item: Watched) = items.putIfAbsent(item.uid, item) == null
            override fun remove(uid: InstrumentUid) = items.remove(uid) != null
        }
        var requests = 0
        val watch = WatchCommand(store) { ticker, board ->
            requests++
            share.takeIf { ticker == "SBER" && board == "TQBR" }
        }
        watch.watch("SBER") shouldContain "Уточните"
        watch.watch("sber tqbr") shouldContain "Добавлено"
        watch.ideas() shouldContain "SBER"
        val command = ResearchCommand({ emptyList() }, watch) {
            NewsPage(listOf(Headline(1, "SBER", now)), false)
        }
        command.news().substringBefore("Другие") shouldContain "SBER"
        detail(restriction("02.12.2026"), emptyList(), watch) shouldContain "В наблюдении · SBER"
        watch.unwatch("SBER") shouldContain "Убрано"
        watch.ideas() shouldContain "пуст"
        requests shouldBe 2
    }

    @Test
    fun `natural position questions accept common russian wording and surrounding whitespace`() {
        val command = ResearchCommand({ listOf(account(share)) }, source = object : NewsSource {
            override fun headlines() = error("unused")
            override fun article(expected: Headline) = error("unused")
        })

        command.question("  Какая моя позиция по SBER?  ") shouldContain "<b>SBER · TQBR</b>"
        command.question("Какая у меня позиция по SBER?") shouldContain "<b>SBER · TQBR</b>"
        command.question("Сколько бумаг у меня SBER?") shouldContain "<b>SBER · TQBR</b>"
        command.question("Покажи мою позицию SBER") shouldContain "<b>SBER · TQBR</b>"
        command.question("Какая моя позиция по SBER TQBR?") shouldContain "<b>SBER · TQBR</b>"
    }

    @Test
    fun `news ranks exact tokens and escapes titles with fixed article links`() {
        val command = ResearchCommand({ listOf(account(share)) }) {
            NewsPage(listOf(Headline(1, "SBERP", now), Headline(2, "<SBER> &", now),
                Headline(3, "RU0009029540", now), Headline(4, "SBER.TEST", now)), true)
        }
        val text = command.news()
        text.substringBefore("Другие") shouldNotContain "SBERP"
        text.substringBefore("Другие") shouldContain "RU0009029540"
        text.substringBefore("Другие") shouldNotContain "SBER.TEST"
        text shouldContain "https://www.moex.com/n2"
        text shouldContain "&lt;SBER&gt; &amp;"
        text shouldContain "02.12.2026 01:00"
        text shouldContain "часть"
    }

    @Test
    fun `position answers stay per account and reject ambiguity without requesting news`() {
        val command = ResearchCommand({ listOf(account(share)) }) { error("secret") }
        val text = command.position("sber")
        text shouldContain "A&amp;B"
        text shouldContain "&lt;bank&gt;"
        text shouldContain "2 шт"
        text shouldNotContain "secret"
        command.news() shouldNotContain "secret"
        command.question("Сколько у меня SBER?") shouldBe text
        command.question("купи SBER") shouldBe null
        val other = share.copy(uid = InstrumentUid("two"), classCode = "OTHER")
        val ambiguous = ResearchCommand({ listOf(account(share), account(other)) }) { error("unexpected") }
        ambiguous.position("SBER") shouldContain "неоднозначен"
        ambiguous.position("SBER OTHER") shouldContain "2 шт"
    }
}
