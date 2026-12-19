package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.MacroCalendar
import ru.enzolu.invest.domain.port.MacroEvent
import ru.enzolu.invest.domain.port.MacroKind

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class JdbcMacroCalendarTest @Autowired constructor(private val history: MacroCalendar) {
    @Test
    fun `retain both dates of one cancellation and preserve the earlier announcement across replays`() {
        val at = Instant.parse("2026-12-09T14:55:18Z")
        val first = MacroEvent(MacroKind.CANCELLED, 9641, at, LocalDate.parse("2026-12-16"))
        val second = first.copy(day = first.day.plusWeeks(1))
        val prior = MacroEvent(MacroKind.ANNOUNCED, 102, at.minusSeconds(1), first.day, "29030,29032")
        val batch = listOf(first, second, prior)
        history.record(batch)
        history.record(batch.reversed())
        history.recent(prior.publishedAt) shouldBe listOf(prior)
        history.recent(at) shouldBe listOf(second, first, prior)
    }
}
