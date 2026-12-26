package ru.enzolu.invest.digest.collect

import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingSource
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.time.MOSCOW

class AgencyRatingSyncTest : IssueRatingRepository, IssueRatingSource {
    private val now = Instant.parse("2026-11-01T21:00:00Z")
    private val isin = "RU0000000011"
    private val bond = sberInstrument(now).copy(type = InstrumentType.BOND, nominal = rub("1000"),
        classCode = "TQCB", isin = isin)
    private val row = IssueRating("НКР", "A+.ru", LocalDate.parse("2026-07-13"), "TBND", "NW",
        "https://ratings.ru/ratings/press-releases/Example-RA-130726/")
    private var last: RatingCheck? = null
    private var rows = listOf(row)
    private var remaining = 1
    private var fail = false
    private var match = true
    private var calls = 0
    private var week: LocalDate? = null
    override fun append(check: RatingCheck) { last = check }
    override fun latest(isins: Set<String>, asOf: Instant) = last?.let { mapOf(it.isin to it) }.orEmpty()
    override fun lastSuccessfulAt(isins: Set<String>, asOf: Instant) = error("unexpected status read")
    override fun reserveAgencyQuery(weekStart: LocalDate): Boolean {
        week = weekStart
        return remaining-- > 0
    }
    private var afterSearch: () -> Unit = {}
    override fun search(isin: String, today: LocalDate) = rows.also { afterSearch() }
    override fun confirm(isin: String, row: IssueRating): Boolean {
        calls++
        if (fail) throw MarketDataException("unavailable")
        return match
    }

    private fun refresh(day: Long) {
        IssueRatingSync(this, this, Clock.fixed(now.plusSeconds(day * 86400), MOSCOW)).refreshCandidate(bond)
    }

    @Test
    fun `CBR response after Moscow midnight uses new week for agency confirmation`() {
        var time = now.minusSeconds(1)
        val clock = object : Clock() {
            override fun getZone() = MOSCOW
            override fun withZone(zone: java.time.ZoneId) = Clock.fixed(time, zone)
            override fun instant() = time
        }
        afterSearch = { time = now }
        IssueRatingSync(this, this, clock).refreshCandidate(bond)
        week shouldBe LocalDate.parse("2026-11-02")
        last!!.confirmedAssignment(now)?.grade shouldBe "A+.ru"
    }

    @Test
    fun `unsupported common grade uses no query and remains informational`() {
        rows = listOf(row.copy(grade = "AAA+.ru"))
        refresh(0)
        week shouldBe null
        last!!.confirmedAssignment(now) shouldBe null
    }

    @Test
    fun `fresh identical rows reuse proof without spending another query but not after 90 days`() {
        refresh(0)
        week shouldBe LocalDate.parse("2026-11-02")
        refresh(1)
        refresh(89)
        last!!.rows!!.single().confirmedAt shouldBe now
        refresh(90)
        last!!.rows!!.single().confirmedAt shouldBe null
        calls shouldBe 1
    }

    @Test
    fun `changed release needs new verification and failed lookup preserves only CBR observation`() {
        refresh(0)
        remaining = 1
        fail = true
        rows = listOf(row.copy(grade = "B.ru"))
        refresh(1)
        last!!.rows shouldBe rows
        calls shouldBe 2
    }

    @Test
    fun `newer withdrawal and ambiguous latest publication never inherit older confirmation`() {
        refresh(0)
        val other = row.copy(agency = "Другие", grade = null, action = "WD")
        rows = listOf(row, other)
        refresh(1)
        last!!.rows shouldBe rows
        rows = listOf(row, other.copy(published = row.published.plusDays(1)))
        refresh(2)
        last!!.rows shouldBe rows
        calls shouldBe 1
    }

    @Test
    fun `agency mismatch is independent from registry outage and empty results`() {
        val today = LocalDate.parse("2026-11-02")
        val sync = IssueRatingSync(this, this, Clock.fixed(now, MOSCOW))
        match = false
        sync.refreshOne(isin, today) shouldBe RatingStage.AGENCY_MISMATCH
        last!!.stage shouldBe RatingStage.AGENCY_MISMATCH
        last!!.rows shouldBe rows
        last!!.confirmedAssignment(now) shouldBe null
        sync.refreshOne(isin, today) shouldBe null
        last = null
        sync.refreshOne(isin, today) shouldBe RatingStage.AGENCY_BUDGET
        last!!.stage shouldBe RatingStage.AGENCY_BUDGET
        last = null
        rows = emptyList()
        sync.refreshOne(isin, today) shouldBe RatingStage.NO_RATING
        last!!.stage shouldBe RatingStage.NO_RATING
        last!!.rows shouldBe emptyList()
        calls shouldBe 1
    }

}
