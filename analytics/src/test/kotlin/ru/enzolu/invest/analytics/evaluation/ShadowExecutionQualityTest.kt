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
    fun `filled buy reports adverse slippage against recommendation reference`() {
        val result = ShadowExecutionEvaluator.evaluate(intent,
            SandboxOrderReceipt("order", 4, 4, "EXECUTION_REPORT_STATUS_FILL", BigDecimal("102"), Instant.EPOCH))

        result.status shouldBe ShadowFillStatus.FILLED
        result.fillRatio shouldBe BigDecimal("1.000000000000")
        result.adverseSlippage shouldBe BigDecimal("0.020000000000")
    }

    @Test
    fun `partial sell reports lower price as adverse and keeps missing price unknown`() {
        val sell = intent.copy(side = TradeSide.SELL)
        val partial = ShadowExecutionEvaluator.evaluate(sell,
            SandboxOrderReceipt("order", 4, 2, "PARTIAL", BigDecimal("98"), Instant.EPOCH))
        val unknown = ShadowExecutionEvaluator.evaluate(intent,
            SandboxOrderReceipt("order", 4, 0, "NEW", null, Instant.EPOCH))

        partial.status shouldBe ShadowFillStatus.PARTIAL
        partial.fillRatio shouldBe BigDecimal("0.500000000000")
        partial.adverseSlippage shouldBe BigDecimal("0.020000000000")
        unknown.status shouldBe ShadowFillStatus.UNKNOWN
        unknown.adverseSlippage shouldBe null
    }
}
