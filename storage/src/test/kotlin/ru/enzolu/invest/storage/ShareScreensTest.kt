package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.LocalDate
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

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class ShareScreensTest @Autowired constructor(private val history: ShareScreens, private val bonds: BondScreens,
    private val funds: FundScreens) {
    @Test fun `one immutable weekly selection including the exact score breakdown`() {
        val week = LocalDate.parse("2026-12-14")
        val item = ScreenCandidate(InstrumentUid("a"), "ABC", "isin", "sector", "123", false,
            "4.5".toBigDecimal(), "7.20".toBigDecimal(), "101".toBigDecimal(), "-0.15".toBigDecimal(),
            setOf("PE", "ROE"))
        val row = ShareScreen(week, week.minusDays(3), ShareNeed.UNDERWEIGHT, 100, 62, 12, listOf(item))
        history.find(week) shouldBe null
        history.save(row) shouldBe true
        history.save(row.copy(candidates = emptyList())) shouldBe false
        history.find(week) shouldBe row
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
}
