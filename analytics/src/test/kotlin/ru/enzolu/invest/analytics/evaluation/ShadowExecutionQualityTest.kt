package ru.enzolu.invest.analytics.evaluation

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.instrument.InstrumentUid
import org.junit.jupiter.api.Test

class ShadowExecutionQualityTest {
    private val intent = ShadowOrderIntent("key", 42, 7, InstrumentUid("share-1"), TradeSide.BUY,
        4, BigDecimal("40"), BigDecimal("105"), false, BigDecimal("100"),
        java.time.LocalDate.parse("2026-12-01"))

    @Test
    fun `a legacy bond fill keeps its volume without comparing points and rubles`() {
        val quality = ShadowExecutionEvaluator.evaluate(intent.copy(bond = true),
            SandboxOrderReceipt("order", 4, 2, "PARTIAL", BigDecimal("10"), Instant.EPOCH))
        quality.status shouldBe ShadowFillStatus.PARTIAL
        quality.fillRatio shouldBe BigDecimal("0.500000000000")
        quality.adverseSlippage shouldBe null
    }

    @Test
    fun `untyped and non-ruble receipts preserve fills but have no comparable slippage`() {
        for (currency in listOf(null, "pt.", "USD")) {
            val result = ShadowExecutionEvaluator.evaluate(intent, SandboxOrderReceipt("order", 4, 4,
                "FILLED", BigDecimal("102"), Instant.EPOCH, currency))
            result.status shouldBe ShadowFillStatus.FILLED
            result.adverseSlippage shouldBe null
        }
    }

    @Test
    fun `filled buy reports adverse slippage against recommendation reference`() {
        val result = ShadowExecutionEvaluator.evaluate(intent,
            SandboxOrderReceipt("order", 4, 4, "EXECUTION_REPORT_STATUS_FILL", BigDecimal("102"), Instant.EPOCH, "rub"))

        result.status shouldBe ShadowFillStatus.FILLED
        result.fillRatio shouldBe BigDecimal("1.000000000000")
        result.adverseSlippage shouldBe BigDecimal("0.020000000000")
    }

    @Test
    fun `partial sell reports lower price as adverse and keeps missing price unknown`() {
        val sell = intent.copy(side = TradeSide.SELL)
        val partial = ShadowExecutionEvaluator.evaluate(sell,
            SandboxOrderReceipt("order", 4, 2, "PARTIAL", BigDecimal("98"), Instant.EPOCH, "RUB"))
        val unknown = ShadowExecutionEvaluator.evaluate(intent,
            SandboxOrderReceipt("order", 4, 0, "NEW", null, Instant.EPOCH))

        partial.status shouldBe ShadowFillStatus.PARTIAL
        partial.fillRatio shouldBe BigDecimal("0.500000000000")
        partial.adverseSlippage shouldBe BigDecimal("0.020000000000")
        unknown.status shouldBe ShadowFillStatus.UNKNOWN
        unknown.adverseSlippage shouldBe null
    }
}
