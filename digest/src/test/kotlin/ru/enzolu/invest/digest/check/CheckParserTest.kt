package ru.enzolu.invest.digest.check

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.policy.TradeSide
import java.math.BigDecimal

class CheckParserTest {
    @Test
    fun `parses English and Russian side, normalizes ticker, and accepts optional price`() {
        CheckParser.parse("buy test@ 2") shouldBe CheckRequest(TradeSide.BUY, "TEST@", 2, null)
        CheckParser.parse("buy SBER 2") shouldBe CheckRequest(TradeSide.BUY, "SBER", 2, null)
        CheckParser.parse("купить sber 2 296.50") shouldBe
            CheckRequest(TradeSide.BUY, "SBER", 2, BigDecimal("296.50"))
        CheckParser.parse("продать SU26246RMFS7 1 98.5") shouldBe
            CheckRequest(TradeSide.SELL, "SU26246RMFS7", 1, BigDecimal("98.5"))
    }

    @Test
    fun `rejects malformed requests without throwing`() {
        listOf("", "buy", "BUY SBER 0", "sell SBER -1", "buy SBER 1 0", "buy SBER 1 NaN",
            "buy SBER 1 1 2", "hold SBER 1", "buy BAD/TICKER 1", "buy BAD@ANY 1", "buy BAD@@ 1").forEach {
            CheckParser.parse(it) shouldBe null
        }
    }
}
