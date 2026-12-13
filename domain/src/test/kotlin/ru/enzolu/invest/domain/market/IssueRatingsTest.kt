package ru.enzolu.invest.domain.market

import io.kotest.matchers.shouldBe
import java.time.LocalDate
import org.junit.jupiter.api.Test

class IssueRatingsTest {
    @Test
    fun `only a valid ISIN can leave the catalogue`() {
        validIsin("RU0000000011") shouldBe true
        listOf(null, "RU0000000012", "internal-uid", "SBER", "RU00000000/1").forEach { validIsin(it) shouldBe false }
    }

    @Test
    fun `structured scale and withdrawal are distinct from an ordinary issue rating`() {
        val row = IssueRating("Agency", "AAA(RU)", LocalDate.parse("2026-10-15"), "TBND", "AF")
        row.structuredFinance shouldBe false
        row.copy(grade = "AAA(ru.sf)").structuredFinance shouldBe true
        row.copy(action = "AF,WD").withdrawn shouldBe true
        row.copy(action = "AF,WDP").withdrawn shouldBe false
    }
}
