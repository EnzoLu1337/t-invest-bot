package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.analysis.DividendChange
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.ScheduledReport
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.DividendIssuer
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.ResearchPages

class EventQueryPlanTest {
    private val now = Instant.parse("2026-12-08T16:05:00Z")
    private val today = LocalDate.parse("2026-12-08")
    private val lead = listOf("FIRST", "SECOND").map {
        ResearchEvent(InstrumentUid(it), it, today, Topic.MOVE)
    }
    private val payout = DividendChange(today, false, DividendIssuer.X5, Money.of("100", CurrencyCode.RUB))
    private val third = ResearchEvent(InstrumentUid("third"), "X5", today, Topic.DIVIDEND, payout)
    private val fourth = ResearchEvent(InstrumentUid("fourth"), "BOND", today, Topic.OFFER)
    private val dividend = Headline(1, "X5 дивиденды", now)
    private val offer = Headline(2, "BOND оферта", now)
    private val calls = mutableListOf<String>()
    private val pages = object : ResearchPages {
        override fun mirror(item: Headline) = null
        override fun rates(source: RateSource) = null
        override fun issuerDividends(issuer: DividendIssuer): Map<LocalDate, Money> {
            calls += issuer.name
            error("offline")
        }
    }

    private fun review(events: List<ResearchEvent>, titles: Map<Headline, Set<InstrumentUid>>) =
        eventNews(EventScan(events, false), true, false, titles, now, pages) {
            calls += "article-${it.id}"
            "checked"
        }

    @Test
    fun `third event uses issuer only even on failure and leaves article for next event`() {
        val html = review(lead + third + fourth, mapOf(dividend to setOf(third.uid!!), offer to setOf(fourth.uid!!)))
        calls shouldBe listOf("X5", "article-2")
        html shouldContain "Не удалось сверить"
        html shouldContain "публикация 1"
        html shouldNotContain "публикация 2"
    }

    @Test
    fun `unread match outside the deep dive is not reported as missing`() {
        val html = review(lead + third, mapOf(dividend to setOf(third.uid!!)))
        calls shouldBe listOf("X5")
        html shouldNotContain "совпадений нет"
        html shouldContain "Текст публикации не запрашивался"
    }

    @Test
    fun `only two leaders get both checks and disabled sources leave articles available`() {
        val events = listOf(DividendIssuer.X5, DividendIssuer.PHOR, DividendIssuer.LKOH).map { issuer ->
            third.copy(uid = InstrumentUid(issuer.name), ticker = issuer.name, evidence = payout.copy(issuer = issuer))
        }
        val matches = events.mapIndexed { i, event -> event to Headline(i + 1, event.ticker, now) }.toMap()
        val scan = EventScan(events, false)
        val plan = EventQueryPlan(scan, matches, null, today, directSources = true)
        plan.direct shouldBe events.toSet()
        plan.selected.map { it.id } shouldBe listOf(1, 2)
        val limited = EventQueryPlan(EventScan(lead + events, false), matches, null, today, directSources = false)
        limited.direct shouldBe emptySet()
        limited.selected.map { it.id } shouldBe listOf(1, 2)
    }

    @Test
    fun `repeated issuer lookup and shared article are each attempted once`() {
        val another = third.copy(date = today.minusDays(1), evidence = payout.copy(record = today.plusDays(2)))
        review(listOf(third, another), mapOf(dividend to setOf(third.uid!!)))
        calls shouldBe listOf("X5", "article-1")
    }

    @Test
    fun `cancelled dividend and future report keep an article slot without a direct lookup`() {
        val cancelled = third.copy(evidence = payout.copy(cancelled = true))
        val scheduled = fourth.copy(date = today.plusDays(1), topic = Topic.REPORT,
            evidence = ScheduledReport(2026, 3, "PERIOD_TYPE_QUARTER", ReportIssuer.PHOR))
        review(lead + cancelled + scheduled, mapOf(dividend to setOf(third.uid!!),
            Headline(3, "PHOR отчётность", now) to setOf(fourth.uid!!)))
        calls shouldBe listOf("article-1", "article-3")
    }
}
