package ru.enzolu.invest.domain.market

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid

class CorporateEventsTest {
    @Test
    fun `event windows have exact calendar boundaries`() {
        val day = LocalDate.parse("2026-08-10")

        val dividend = EventWindow.of(day, CorporateKind.DIVIDEND)
        dividend.from shouldBe day.minusDays(90)
        dividend.through shouldBe day.plusDays(90)
        (dividend.from in dividend) shouldBe true
        (dividend.through.plusDays(1) in dividend) shouldBe false
        EventWindow.of(day, CorporateKind.REPORT).from shouldBe day.minusDays(14)
        EventWindow.of(day, CorporateKind.DIVIDEND, day.minusDays(500)).from shouldBe day.minusDays(365)
    }

    @Test
    fun `inverted event window is rejected`() {
        val day = LocalDate.parse("2026-08-10")

        shouldThrow<IllegalArgumentException> { EventWindow(day, day.minusDays(1)) }
    }

    @Test
    fun `report cannot appear in dividend check`() {
        val day = LocalDate.parse("2026-08-10")
        val at = Instant.parse("2026-08-10T12:00:00Z")
        shouldThrow<IllegalArgumentException> {
            CorporateCheck(
                CorporateKey(InstrumentUid("share-a"), CorporateKind.DIVIDEND),
                EventWindow(day, day),
                at,
                at,
                listOf(ReportRow(at, 2026, 1, "Q1")),
            )
        }
    }

    @Test
    fun `check rejects a completion before attempt`() {
        val day = LocalDate.parse("2026-08-10")
        val attemptedAt = Instant.parse("2026-08-10T12:00:01Z")
        val completedAt = Instant.parse("2026-08-10T12:00:00Z")

        shouldThrow<IllegalArgumentException> {
            CorporateCheck(
                CorporateKey(InstrumentUid("share-a"), CorporateKind.DIVIDEND),
                EventWindow(day, day),
                attemptedAt,
                completedAt,
                emptyList(),
            )
        }
    }

    @Test
    fun `check detaches caller-owned rows`() {
        val day = LocalDate.parse("2026-08-10")
        val at = Instant.parse("2026-08-10T12:00:00Z")
        val callerRows = mutableListOf<CorporateRow>(DividendRow(at, null))
        val check = CorporateCheck(
            CorporateKey(InstrumentUid("share-a"), CorporateKind.DIVIDEND),
            EventWindow(day, day),
            at,
            at,
            callerRows,
        )

        callerRows.clear()

        check.rows shouldBe listOf(DividendRow(at, null))
        shouldThrow<UnsupportedOperationException> { (check.rows as MutableList).clear() }
    }

    @Test
    fun `copy can update timestamps and represent unavailable rows`() {
        val day = LocalDate.parse("2026-08-10")
        val attemptedAt = Instant.parse("2026-08-10T12:00:00Z")
        val completedAt = Instant.parse("2026-08-10T12:00:01Z")
        val updatedAttemptedAt = Instant.parse("2026-08-10T13:00:00Z")
        val updatedCompletedAt = Instant.parse("2026-08-10T13:00:01Z")
        val original = CorporateCheck(
            CorporateKey(InstrumentUid("share-a"), CorporateKind.DIVIDEND),
            EventWindow(day, day),
            attemptedAt,
            completedAt,
            emptyList(),
        )

        original.rows shouldBe emptyList()
        original.failure shouldBe null

        val copy = original.copy(
            attemptedAt = updatedAttemptedAt,
            completedAt = updatedCompletedAt,
            rows = null,
            failure = CorporateFailure.UNAVAILABLE,
        )

        copy.attemptedAt shouldBe updatedAttemptedAt
        copy.completedAt shouldBe updatedCompletedAt
        copy.rows shouldBe null
        copy.failure shouldBe CorporateFailure.UNAVAILABLE
        copy.key shouldBe original.key
        copy.window shouldBe original.window
        copy.id shouldBe original.id
    }

    @Test
    fun `copy preserves defensive row boundary and defaults`() {
        val day = LocalDate.parse("2026-08-10")
        val at = Instant.parse("2026-08-10T12:00:00Z")
        val callerRows = mutableListOf<CorporateRow>(DividendRow(at, null))
        val original = CorporateCheck(
            CorporateKey(InstrumentUid("share-a"), CorporateKind.DIVIDEND),
            EventWindow(day, day),
            at,
            at,
            listOf(DividendRow(at, null)),
        )

        val copy = original.copy(rows = callerRows)
        callerRows.clear()

        copy.rows shouldBe listOf(DividendRow(at, null))
        original.rows shouldBe listOf(DividendRow(at, null))
        shouldThrow<UnsupportedOperationException> { (copy.rows as MutableList<CorporateRow>).clear() }
        original.copy().let {
            it.key shouldBe original.key
            it.window shouldBe original.window
            it.attemptedAt shouldBe original.attemptedAt
            it.completedAt shouldBe original.completedAt
            it.rows shouldBe original.rows
            it.failure shouldBe original.failure
            it.id shouldBe original.id
        }
    }

    @Test
    fun `successful empty rows cannot carry failure`() {
        val day = LocalDate.parse("2026-08-10")
        val at = Instant.parse("2026-08-10T12:00:00Z")

        shouldThrow<IllegalArgumentException> {
            CorporateCheck(
                CorporateKey(InstrumentUid("share-a"), CorporateKind.DIVIDEND),
                EventWindow(day, day),
                at,
                at,
                emptyList(),
                CorporateFailure.INVALID,
            )
        }
    }
}
