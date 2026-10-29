package ru.enzolu.invest.domain.time

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test

class MarketTimeTest {

    @Test
    fun `late UTC evening is already the next day in Moscow`() {
        Instant.parse("2026-10-28T21:30:00Z").moscowDate() shouldBe LocalDate.parse("2026-10-29")
    }

    @Test
    fun `UTC afternoon is the same day in Moscow`() {
        Instant.parse("2026-10-28T16:15:00Z").moscowDate() shouldBe LocalDate.parse("2026-10-28")
    }
}
