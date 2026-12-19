package ru.enzolu.invest.llm

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.domain.port.LlmLedger
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import ru.enzolu.invest.domain.port.LlmCall

class CallMeterTest {
    private val ledger = object : LlmLedger {
        var unavailable = false
        override fun reserve(at: Instant, task: LlmTask, model: String?, limit: Int): Long {
            if (unavailable) error("private")
            return 1L
        }
        override fun finish(id: Long, result: LlmUsage) = error("private")
        override fun calls(day: LocalDate) = emptyList<LlmCall>()
    }

    @Test
    fun `unavailable admission prevents dispatch while failed completion keeps the one answer`() {
        val meter = CallMeter(ledger, Clock.systemUTC(), 1)
        var calls = 0
        meter.measure(LlmTask.IDEAS, "test") { ++calls } shouldBe 1
        ledger.unavailable = true
        shouldThrow<OmniRouteCallException> {
            meter.measure(LlmTask.IDEAS, "test") { ++calls }
        }.reason shouldBe NoCommentary.LEDGER_UNAVAILABLE
        calls shouldBe 1
    }

    @Test
    fun `configured per million prices split cached tokens once and never replace explicit zero`() {
        val prices = ModelPrices("vendor/model=2,8,0.5;other=1,3")
        val tokens = LlmUsage(true, null, 1000, 100, 400)
        val estimate = prices.apply("vendor/model", tokens)
        estimate.costUsd?.toPlainString() shouldBe "0.0022"
        estimate.estimated shouldBe true
        val free = tokens.copy(costUsd = 0.toBigDecimal())
        prices.apply("vendor/model", free) shouldBe free
        prices.apply("vendor/model", tokens.copy(cached = null)).costUsd shouldBe null
        prices.apply("other", tokens.copy(cached = null)).costUsd?.toPlainString() shouldBe "0.0013"
        prices.apply("unknown", tokens) shouldBe tokens
        prices.apply(null, tokens) shouldBe tokens
        prices.apply("other", tokens.copy(input = null)).costUsd shouldBe null
        listOf("private=-1,2", "private=NaN,2", "private=1,2;private=3,4").forEach {
            shouldThrow<IllegalArgumentException> { ModelPrices(it) }.message?.contains("private") shouldBe false
        }
    }
}
