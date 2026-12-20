package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.Instant
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.CandidateFeeds
import ru.enzolu.invest.domain.port.ArticleSource
import ru.enzolu.invest.domain.port.CandidateExcerpt
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.CompanyFigures
import ru.enzolu.invest.domain.port.DailyHeadlines
import ru.enzolu.invest.domain.port.WeeklyFigures
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.Ttm
import java.time.LocalDate
import ru.enzolu.invest.domain.port.BoardQuote
import ru.enzolu.invest.domain.port.CandidateReview
import ru.enzolu.invest.domain.port.CandidateReviews
import ru.enzolu.invest.domain.port.Exclusion
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.BondCandidate
import ru.enzolu.invest.domain.port.BondScreen
import ru.enzolu.invest.domain.port.BondScreens
import ru.enzolu.invest.domain.port.BondNeed
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.domain.port.FundListing
import ru.enzolu.invest.domain.port.FundNeed
import ru.enzolu.invest.domain.port.FundScreen
import ru.enzolu.invest.domain.port.FundScreens
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.ShareNeed
import ru.enzolu.invest.domain.port.CandidateKind
import ru.enzolu.invest.domain.port.CandidateLifecycle
import ru.enzolu.invest.domain.port.CandidateLifecycleEntry
import ru.enzolu.invest.domain.port.CandidateTransition

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class ShareScreensTest @Autowired constructor(private val history: ShareScreens, private val bonds: BondScreens,
    private val funds: FundScreens, private val reviews: CandidateReviews, private val feeds: CandidateFeeds,
    private val lifecycle: CandidateLifecycle) {
    @Test fun `one immutable weekly selection including the exact score breakdown`() {
        val week = LocalDate.parse("2026-12-14")
        val item = ScreenCandidate(InstrumentUid("a"), "ABC", "isin", "sector", "123", false,
            "4.5".toBigDecimal(), "7.20".toBigDecimal(), "101".toBigDecimal(), "-0.15".toBigDecimal(),
            setOf("PE", "ROE"), "6.75".toBigDecimal())
        val row = ShareScreen(week, week.minusDays(3), ShareNeed.UNDERWEIGHT, 100, 62, 12, listOf(item))
        history.find(week) shouldBe null
        history.save(row) shouldBe true
        history.save(row.copy(candidates = emptyList())) shouldBe false
        history.find(week) shouldBe row
        history.find(week)!!.candidates.single().dividendYield shouldBe "6.75".toBigDecimal()
        history.find(week.plusWeeks(1)) shouldBe null
    }

    @Test fun `bond evidence is immutable and independent of existing share weeks`() {
        val week = LocalDate.parse("2026-12-14")
        val item = BondCandidate(InstrumentUid("one"), "ABC", "isin", "financial", "123", false, true,
            "TQCB", week.plusYears(3), "14.30".toBigDecimal(), 730, "13.25".toBigDecimal(),
            500.toBigDecimal(), "A-", true, true)
        val row = BondScreen(week, week.minusDays(3), BondNeed.REPLACEMENT, 12, 4, listOf(item))
        bonds.find(week) shouldBe null
        bonds.save(row) shouldBe true
        bonds.save(row.copy(candidates = emptyList())) shouldBe false
        bonds.find(week) shouldBe row
        history.find(week) shouldBe null
    }

    @Test fun `immutable weekly fund evidence preserves fees and unknowns`() {
        val week = LocalDate.parse("2026-12-14")
        val item = FundListing(InstrumentUid("one"), "TEST", "isin", "Fund", null, "equity", false,
            true, "0.250000000".toBigDecimal())
        val row = FundScreen(week, week.minusDays(3), FundNeed.EXCESS_CASH, 30, 12, "0.50".toBigDecimal(),
            listOf(FundCandidate(item, 123.toBigDecimal(), false, true)))
        funds.find(week) shouldBe null
        funds.save(row) shouldBe true
        funds.save(row.copy(candidates = emptyList())) shouldBe false
        funds.find(week) shouldBe row
        val empty = row.copy(week = week.plusWeeks(1), candidates = emptyList(), medianFee = null)
        funds.save(empty) shouldBe true
        funds.find(empty.week) shouldBe empty
    }

    @Test fun `one immutable observation per Moscow day and active exclusions survive week boundaries`() {
        val day = LocalDate.parse("2026-12-17")
        val at = Instant.parse("2026-12-16T21:00:00Z")
        val quote = BoardQuote("TQCB", "TEST", "RU0000000011", day.minusDays(1), "99.25".toBigDecimal(),
            1, 2, "SUR", day.plusYears(3), "USD")
        val row = CandidateReview(InstrumentUid("bond"), at, quote, Exclusion.NON_RUB_NOMINAL, day.plusDays(60))
        val share = CandidateReview(InstrumentUid("share"), at, quote.copy(board = "TQBR", ticker = "SBER",
            isin = "RU0009029540", maturity = null, faceUnit = null), null, null)
        reviews.save(row) shouldBe true
        reviews.save(row.copy(reason = null, cooldownUntil = null)) shouldBe false
        reviews.save(share) shouldBe true
        reviews.current(day.minusDays(1)) shouldBe emptyList()
        reviews.current(day).toSet() shouldBe setOf(row, share)
        reviews.current(day.plusDays(59)) shouldBe listOf(row)
        reviews.current(day.plusDays(60)) shouldBe emptyList()
    }

    @Test fun `news rolls at Moscow midnight and public broker figures on Monday with inclusive cutoffs`() {
        val at = Instant.parse("2026-12-16T21:00:00Z")
        val page = DailyHeadlines(at, NewsPage(listOf(Headline(34, "ABC & XYZ", at.minusSeconds(5))), true))
        val data = AssetFigures("a", mapOf(Ttm.FCF to Money.of("-25.00", CurrencyCode.RUB)), null)
        val rows = WeeklyFigures(at, listOf(CompanyFigures(InstrumentUid("listing"), "ABC", "isin", data)))
        feeds.save(page) shouldBe true
        feeds.save(rows) shouldBe true
        feeds.save(page.copy(checkedAt = at.plusSeconds(5))) shouldBe false
        feeds.save(rows.copy(checkedAt = at.plusSeconds(86400))) shouldBe false
        feeds.news(at.minusSeconds(1)) shouldBe null
        feeds.figures(at.minusSeconds(1)) shouldBe null
        feeds.news(at) shouldBe page
        feeds.news(at.plusSeconds(86400)) shouldBe null
        feeds.figures(at.plusSeconds(86400)) shouldBe rows
        feeds.figures(at.plusSeconds(4 * 86400)) shouldBe null
    }

    @Test fun `candidate excerpts are immutable per endpoint and Moscow day and exclude future reads`() {
        val at = Instant.parse("2026-12-17T20:59:59Z")
        val iss = CandidateExcerpt(123, ArticleSource.ISS, Publication("quoted", at))
        val web = iss.copy(source = ArticleSource.WEBSITE)
        feeds.save(iss) shouldBe true
        feeds.save(iss.copy(publication = Publication("replacement", at))) shouldBe false
        feeds.save(web) shouldBe true
        feeds.excerpts(at.minusSeconds(1)) shouldBe emptyList()
        feeds.excerpts(at) shouldBe listOf(iss, web)
        feeds.excerpts(at.plusSeconds(1)) shouldBe emptyList()
    }

    @Test fun `candidate lifecycle keeps one transition per week`() {
        val week = LocalDate.parse("2026-12-14")
        val at = Instant.parse("2026-12-17T20:59:59Z")
        val entry = CandidateLifecycleEntry(week, InstrumentUid("candidate"), CandidateKind.SHARE, 3,
            CandidateTransition.NEW, "weekly-screen", at, "12:share;")

        lifecycle.save(entry) shouldBe true
        lifecycle.save(entry.copy(score = 4, status = CandidateTransition.CHANGED)) shouldBe false
        lifecycle.find(week) shouldBe listOf(entry)
    }
}
