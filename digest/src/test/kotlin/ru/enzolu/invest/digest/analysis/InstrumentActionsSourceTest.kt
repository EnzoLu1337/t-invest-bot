package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.enzolu.invest.domain.instrument.InstrumentUid

class InstrumentActionsSourceTest {
    private val action = """
        actions:
          - from: old
            to: new
            effective_at: 2026-03-02T00:00:00+03:00
            new_units: 3
            old_units: 1
            source: issuer bulletin
    """.trimIndent()

    @Test
    fun `trading date sets Moscow session boundary and cannot compete with an instant`(@TempDir dir: Path) {
        val path = dir.resolve("instrument-actions.yaml")
        val source = FileInstrumentActionsSource(path)
        val uid = InstrumentUid("old")
        val trading = action.replace("to: new", "to: old")
            .replace("effective_at: 2026-03-02T00:00:00+03:00", "trading_date: 2026-03-02")
        Files.writeString(path, trading)
        val events = requireNotNull(source.load())
        val boundary = java.time.Instant.parse("2026-03-01T21:00:00Z")
        val date = java.time.LocalDate.parse("2026-03-02")
        events.splits(uid, boundary.minusNanos(1)).between(date.minusDays(1), date) shouldBe null
        events.splits(uid, boundary).between(date.minusDays(1), date)!!.newUnits shouldBe 3.toBigDecimal()
        Files.writeString(path, action + "\n    trading_date: 2026-03-02")
        source.load() shouldBe null
    }

    @Test
    fun `missing file means no actions but malformed or conflicting evidence blocks FIFO`(@TempDir dir: Path) {
        val path = dir.resolve("instrument-actions.yaml")
        val source = FileInstrumentActionsSource(path)
        source.load()!!.uids.isEmpty() shouldBe true
        Files.writeString(path, action)
        source.load()!!.uids shouldBe setOf(InstrumentUid("old"), InstrumentUid("new"))
        for (invalid in listOf(action.replace("issuer bulletin", ""), action.replace("+03:00", ""),
            action.replace("new_units: 3", "new_units: 0"), action.replace("old_units: 1", "old_units: 0.5"),
            action + "\n    from: other", action + "\n    sources: other", action + "\n" + action.substringAfter('\n'),
            "actions: [", "{}")) {
            Files.writeString(path, invalid)
            source.load() shouldBe null
        }
        FileInstrumentActionsSource(dir).load() shouldBe null
    }
}
