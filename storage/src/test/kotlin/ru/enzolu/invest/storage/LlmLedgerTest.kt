package ru.enzolu.invest.storage

import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.concurrent.Executors
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import ru.enzolu.invest.domain.time.moscowDate

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
class LlmLedgerTest @Autowired constructor(private val ledger: LlmLedger) {
    @Test fun `assistant and deep calls share the ledger cap`() {
        val at = Instant.parse("2026-03-10T12:00:00Z")
        ledger.reserve(at, LlmTask.ASSISTANT, "medium", 2)
        ledger.reserve(at, LlmTask.DEEP, "strong", 2)
        ledger.reserve(at, LlmTask.DIGEST, "other", 2) shouldBe null
        ledger.calls(at.moscowDate()).map { it.task } shouldBe listOf(LlmTask.ASSISTANT, LlmTask.DEEP)
    }

    @Test
    fun `parallel reservations stop at daily cap even before completion and reset at Moscow midnight`() {
        val at = Instant.parse("2026-03-01T20:59:59.999999999Z")
        val ids = Executors.newFixedThreadPool(5).use { pool ->
            (1..10).map { pool.submit<Long?> { ledger.reserve(at, LlmTask.DIGEST, "test-model", 3) } }
                .mapNotNull { it.get() }
        }
        ids.distinct().size shouldBe 3
        val usage = LlmUsage(true, "0.001234567".toBigDecimal(), 30, 8, 12, estimated = true)
        ledger.finish(ids.first(), usage)
        ledger.finish(ids.last(), LlmUsage(false))
        val report = ledger.calls(at.moscowDate())
        report.size shouldBe 3
        report.map { it.usage }.toSet() shouldBe setOf(null, usage, LlmUsage(false))
        ledger.reserve(at, LlmTask.IDEAS, "second", 3) shouldBe null
        ledger.reserve(at.plusNanos(1), LlmTask.SEARCH, null, 1)
        ledger.calls(at.plusNanos(1).moscowDate()).single().task shouldBe LlmTask.SEARCH
    }
}
