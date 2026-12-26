package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import ru.enzolu.invest.config.WebCostService
import ru.enzolu.invest.config.WebDigestSource
import ru.enzolu.invest.domain.digest.DigestRun
import ru.enzolu.invest.domain.port.DigestRunStore
import ru.enzolu.invest.domain.port.LlmCall
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage

class WebAssistantCostDigestTest {
    private val now = Instant.parse("2026-12-22T08:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @org.junit.jupiter.api.Test
    fun `cost response exposes successful calls and remaining daily budget`() {
        val ledger = object : LlmLedger {
            override fun reserve(at: Instant, task: LlmTask, model: String?, limit: Int) = 1L
            override fun finish(id: Long, result: LlmUsage) = Unit
            override fun calls(day: LocalDate) = listOf(
                LlmCall(LlmTask.ASSISTANT, "model", LlmUsage(true, BigDecimal("0.12"), 10, 4)),
                LlmCall(LlmTask.DEEP, "model", LlmUsage(false)),
            )
        }

        val response = WebCostService(ledger, clock, 80).read()

        response.state shouldBe "PARTIAL"
        response.requests shouldBe 2
        response.successful shouldBe 1
        response.failed shouldBe 1
        response.remaining shouldBe 78
        response.costUsd shouldBe "0.12"
    }

    @org.junit.jupiter.api.Test
    fun `unfinished reservations consume the limit without reporting failure or free usage`() {
        val ledger = object : LlmLedger {
            override fun reserve(at: Instant, task: LlmTask, model: String?, limit: Int) = 1L
            override fun finish(id: Long, result: LlmUsage) = Unit
            override fun calls(day: LocalDate) = listOf(LlmCall(LlmTask.DIGEST, "model", null))
        }
        val response = WebCostService(ledger, clock, 1).read()
        response.failed shouldBe 0
        response.remaining shouldBe 0
        response.costUsd shouldBe null
    }

    @org.junit.jupiter.api.Test
    fun `digest source keeps explicit unavailable state when no persisted run exists`() {
        val store = object : DigestRunStore {
            override fun recoveryDates() = emptyList<LocalDate>()
            override fun <T : Any> tryWithDate(date: LocalDate, block: (ru.enzolu.invest.domain.port.LockedDigestDate) -> T): T? = null
        }

        val response = WebDigestSource(store, clock).read()

        response.state shouldBe "UNAVAILABLE"
        response.parts shouldBe emptyList()
    }
}
