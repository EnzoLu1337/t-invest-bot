package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.ScreenCandidate
import ru.enzolu.invest.domain.port.ShareScreen
import ru.enzolu.invest.domain.port.ShareScreens
import ru.enzolu.invest.domain.port.ShareNeed

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class ShareScreensTest @Autowired constructor(private val history: ShareScreens) {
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
}
