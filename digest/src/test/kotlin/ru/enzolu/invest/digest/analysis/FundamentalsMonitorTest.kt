package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.facts.modelRequest
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.matchTitles
import ru.enzolu.invest.digest.run.DigestRunFixture
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.digest.render.WatchCommand
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.ConsensusForecast
import ru.enzolu.invest.domain.port.ConsensusSource
import ru.enzolu.invest.domain.port.CbrEvents
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.FundamentalSample
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.FundamentalsSource
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist

class FundamentalsMonitorTest {
    private val now = Instant.parse("2026-12-13T21:00:00Z")
    private val uid = InstrumentUid("private-id")
    private val watched = mutableListOf(Watched(uid, "A&B", "TQBR", null))
    private val rows = mutableListOf<FundamentalSample>()
    private val history = object : FundamentalsHistory {
        override fun append(sample: FundamentalSample) = rows.add(sample)
        override fun recent(uids: Set<InstrumentUid>, at: Instant) =
            rows.filter { it.uid in uids && it.checkedAt <= at }.sortedByDescending { it.checkedAt }.groupBy { it.uid }
    }
    private val watch = WatchCommand(object : Watchlist {
        override fun entries() = watched.toList()
        override fun add(item: Watched) = error("no writes")
        override fun remove(uid: InstrumentUid) = error("no writes")
    }) { _, _ -> error("no lookup") }

    private fun figures(revenue: String, profit: String, currency: CurrencyCode = CurrencyCode.RUB) =
        AssetFigures("asset", mapOf(Ttm.REVENUE to Money.of(revenue, currency),
            Ttm.PROFIT to Money.of(profit, currency)), "6.4".toBigDecimal())

    private fun consensus(forUid: InstrumentUid = uid) = ConsensusForecast(
        uid = forUid,
        createdAt = now.minusSeconds(60),
        prognosisDate = LocalDate.of(2027, 6, 30),
        currency = CurrencyCode.RUB,
        targetPrice = "125.5".toBigDecimal(),
        targetLow = "100".toBigDecimal(),
        targetHigh = "150".toBigDecimal(),
        buy = 3,
        hold = 2,
        sell = 1,
        consensus = 1,
    )
    private var calls = 0
    private val articles = mutableListOf<Int>()
    private var feeds = 0
    private fun news(): ResearchCommand {
        watched[0] = watched.first().copy(ticker = "TEST")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val page = NewsPage(listOf(
            Headline(1, "TEST чистая прибыль", now),
            Headline(2, "TEST дивиденды", now),
            Headline(3, "OTHER выручка", now),
            Headline(4, "TEST выручка", now.plusSeconds(1)),
            Headline(5, "TEST выручка", now.minusSeconds(3 * 86400)),
            Headline(6, "TEST рост выручки", now.minusSeconds(60)),
        ), false)
        return ResearchCommand({ emptyList() }, watch, clock = clock,
            fundamentals = FundamentalsMonitor({ throw AssertionError("broker refresh") }, history, clock),
            cbr = CbrEvents { feeds++; page },
            source = object : NewsSource {
                override fun headlines() = page.also { feeds++ }
                override fun article(expected: Headline): Publication {
                    articles += expected.id
                    return Publication("Сообщение", now)
                }
            })
    }

    @Test
    fun `a stored revenue change alone finds recent matching titles and keeps broker data local`() {
        val cmd = news()
        rows += FundamentalSample(uid, now.minusSeconds(1), figures("100", "1"))
        cmd.events()
        feeds shouldBe 0
        rows += FundamentalSample(uid, now, figures("120", "1"))
        val review = cmd.events()
        feeds shouldBe 2
        review shouldContain "TEST (наблюдение)"
        review shouldContain "Выручка"
        review shouldContain "14.12.2026"
        review shouldContain "press/event/?id=6"
        articles shouldBe listOf(6)
        val fixture = DigestRunFixture().modelEligibleInput
        val input = fixture.copy(sheet = fixture.sheet.copy(capturedAt = now))
        val result = cmd.digest(input)
        result.research.lines.joinToString("\n") shouldContain "press/event/?id=6"
        result.research.lines.joinToString("\n") shouldNotContain "/news"
        articles shouldBe listOf(6, 6)
        result.modelRequest()!! shouldBe input.modelRequest()
    }

    @Test
    fun `news ranks the changed metric before generic titles and freezes the review on first display`() {
        val cmd = news()
        rows += FundamentalSample(uid, now.minusSeconds(1), figures("100", "1"))
        rows += FundamentalSample(uid, now, figures("120", "1"))
        val report = cmd.report()
        report.items.first().id shouldBe 6
        articles shouldBe emptyList()
        rows.clear()
        watched.clear()
        repeat(2) { report.eventReview!!.value shouldContain "press/event/?id=6" }
        articles shouldBe listOf(6)
        feeds shouldBe 2
    }

    @Test
    fun `profit matches reported losses but not arrival verbs or adjacent metrics`() {
        rows += FundamentalSample(uid, now.minusSeconds(1), figures("100", "1"))
        rows += FundamentalSample(uid, now, figures("100", "-1"))
        val monitor = FundamentalsMonitor({ error("no refresh") }, history, Clock.fixed(now, ZoneOffset.UTC))
        val events = monitor.events(emptyList(), watched, now)
        val titles = listOf("прибыл в Москву", "прибыльность", "падение выручки", "рост убытка")
            .mapIndexed { index, text -> Headline(index + 1, text, now.minusSeconds(index.toLong())) }
        val matches = matchTitles(EventScan(events, false), titles.associateWith { setOf(uid) }, now)
        matches.values.single()?.id shouldBe 4
    }

    @Test
    fun `ambiguous ticker and immaterial changes do not link articles`() {
        val cmd = news()
        rows += FundamentalSample(uid, now.minusSeconds(1), figures("100", "1"))
        rows += FundamentalSample(uid, now, figures("119", "1"))
        cmd.events()
        feeds shouldBe 0
        rows[1] = FundamentalSample(uid, now, figures("120", "1"))
        watched += Watched(InstrumentUid("other"), "TEST", "OTHER", null)
        cmd.events() shouldNotContain "press/event/"
        feeds shouldBe 2
        articles shouldBe emptyList()
    }

    private var fail = false
    private fun command(at: Instant = now): ResearchCommand {
        val clock = Clock.fixed(at, ZoneOffset.UTC)
        val source = FundamentalsSource {
            calls++
            if (fail) error("private-error")
            mapOf(uid to figures("120", "-10"))
        }
        return ResearchCommand({ emptyList() }, watch, clock = clock,
            fundamentals = FundamentalsMonitor(source, history, clock)) { error("no public requests") }
    }

    @Test
    fun `first sample stays local and missing assets back off even on partial success`() {
        watched.add(Watched(InstrumentUid("absent"), "MISS", "TQBR", null))
        val cmd = command()
        cmd.events() shouldNotContain "A&amp;B"
        calls shouldBe 0
        val html = cmd.fundamentals()
        html shouldContain "A&amp;B"
        html shouldContain "Первая проверка"
        html shouldContain "1 из 2"
        html shouldContain "P/E 6,40"
        html shouldContain "MISS"
        html shouldNotContain "private-id"
        cmd.fundamentals() shouldBe html
        cmd.events() shouldNotContain "A&amp;B"
        calls shouldBe 1
        rows.size shouldBe 1
    }

    @Test
    fun `compare ttm at inclusive threshold and show sign change only from stored data in events`() {
        rows.add(FundamentalSample(uid, now.minusSeconds(1), figures("100", "1")))
        val cmd = command()
        cmd.events() shouldNotContain "A&amp;B"
        val html = cmd.fundamentals()
        html shouldContain "Выручка +20,0 %"
        html shouldContain "Прибыль стала отрицательной"
        html shouldContain "13.12.2026"
        cmd.events() shouldContain "A&amp;B"
        cmd.events() shouldContain "/news fundamentals"
        watched.clear()
        cmd.events() shouldNotContain "A&amp;B"
        calls shouldBe 1
    }

    @Test
    fun `changed identity currency missing metric or small movement cannot trigger`() {
        for (prior in listOf(figures("1", "3").copy(assetUid = "old"), figures("1", "3", CurrencyCode.USD),
            figures("101", "-9").copy(pe = "55".toBigDecimal()),
            AssetFigures("asset", mapOf(Ttm.FCF to Money.of("20", CurrencyCode.RUB)), null))) {
            rows.clear()
            rows.add(FundamentalSample(uid, now.minusSeconds(1), prior))
            val cmd = command()
            cmd.fundamentals()
            cmd.events() shouldNotContain "A&amp;B"
        }
    }

    @Test
    fun `failed broker response is sanitized and does not use stale data`() {
        rows.add(FundamentalSample(uid, now.minusSeconds(1), figures("100", "3")))
        fail = true
        val cmd = command()
        cmd.fundamentals() shouldContain "0 из 1"
        cmd.fundamentals() shouldNotContain "private-error"
        calls shouldBe 1
        rows.size shouldBe 1
    }

    @Test
    fun `held shares deduplicate across accounts and watches without including funds zero positions or other boards`() {
        val rub = Money.of("1", CurrencyCode.RUB)
        val share = Instrument(uid, "f", "ABC", "TQBR", null, InstrumentType.SHARE, "ABC", null,
            1, CurrencyCode.RUB, null, emptySet(), null, now)
        val shares = listOf(share, share.copy(uid = InstrumentUid("held")),
            share.copy(uid = InstrumentUid("fund"), type = InstrumentType.ETF),
            share.copy(uid = InstrumentUid("other"), classCode = "OTHER"),
            share.copy(uid = InstrumentUid("zero")))
        fun account(id: Long) = AccountSync(Account(id, "synthetic", AccountKind.REAL, "", true),
            PortfolioSnapshot(id, now.atZone(ZoneOffset.UTC).toLocalDate(), now, rub, rub, shares.map {
                Position(it.uid, (if (it.uid.value == "zero") 0 else 1).toBigDecimal(), rub, null, null, null, null)
            }), ConsistencyReport(emptyList(), true), shares.associateBy { it.uid }, 0)
        val requests = mutableListOf<Set<InstrumentUid>>()
        val monitor = FundamentalsMonitor({ ids ->
            requests.add(ids)
            ids.associateWith { figures("1", "-1") }
        }, history, Clock.fixed(now, ZoneOffset.UTC))
        val accounts = listOf(account(1), account(2))
        monitor.refresh(accounts, watched) shouldBe 0
        monitor.refresh(accounts, watched) shouldBe 0
        requests.single() shouldBe setOf(uid, InstrumentUid("held"))
    }

    @Test
    fun `consensus is loaded only for due fundamentals and is retained on the sample`() {
        val secondUid = InstrumentUid("second")
        watched += Watched(secondUid, "SECOND", "TQBR", null)
        rows += FundamentalSample(uid, now, figures("100", "1"))
        val requested = mutableListOf<Set<InstrumentUid>>()
        val consensusSource = ConsensusSource { ids ->
            requested += ids
            ids.associateWith(::consensus)
        }
        val monitor = FundamentalsMonitor(
            FundamentalsSource { ids -> ids.associateWith { figures("120", "2") } },
            history,
            Clock.fixed(now, ZoneOffset.UTC),
            consensusSource,
        )

        monitor.refresh(emptyList(), watched) shouldBe 0

        requested.single() shouldBe setOf(secondUid)
        rows.single { it.uid == secondUid }.figures.consensus shouldBe consensus(secondUid)
    }

    @Test
    fun `consensus provider failure does not discard a valid fundamentals sample`() {
        val monitor = FundamentalsMonitor(
            FundamentalsSource { ids -> ids.associateWith { figures("120", "2") } },
            history,
            Clock.fixed(now, ZoneOffset.UTC),
            ConsensusSource { error("provider unavailable") },
        )

        monitor.refresh(emptyList(), watched) shouldBe 0

        rows.single().figures.consensus shouldBe null
    }

    @Test
    fun `consensus interruption restores the interrupt flag`() {
        val monitor = FundamentalsMonitor(
            FundamentalsSource { ids -> ids.associateWith { figures("120", "2") } },
            history,
            Clock.fixed(now, ZoneOffset.UTC),
            ConsensusSource { throw InterruptedException("interrupted") },
        )

        try {
            org.junit.jupiter.api.Assertions.assertThrows(InterruptedException::class.java) {
                monitor.refresh(emptyList(), watched)
            }
            Thread.interrupted() shouldBe true
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `shrinking loss uses absolute base and incomplete comparisons show how many metrics were checked`() {
        rows.add(FundamentalSample(uid, now.minusSeconds(1), figures("120", "-12.5")))
        val html = command().fundamentals()
        html shouldContain "Прибыль +20,0 %"
        html shouldContain "Сопоставлено 2 из 4"
    }
}
