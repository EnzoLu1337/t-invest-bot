package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.money.*
import ru.enzolu.invest.domain.operation.*

class CommissionCalculatorTest {
    private val uid = InstrumentUid("sber")
    private val now = Instant.parse("2026-11-09T12:00:00Z")
    private val instrument = Instrument(uid, "figi", "SBER", "TQBR", null, InstrumentType.SHARE, "Sber",
        "financial", 1, CurrencyCode.RUB, null, emptySet(), null, now)
    private fun op(id: String, parent: String?, type: OperationType, amount: String, ts: String,
                   state: OperationState = OperationState.EXECUTED) = Operation(
        id, 1, parent, Instant.parse(ts), type, type.name, state, uid, BigDecimal.ONE, null,
        Money.of(amount, CurrencyCode.RUB),
    )

    @Test
    fun `linked RUB fees divide by linked executed trade amounts and respect the window`() {
        val operations = listOf(
            op("buy-1", null, OperationType.BUY, "-1000", "2026-11-01T10:00:00Z"),
            op("fee-1", "buy-1", OperationType.BROKER_FEE, "-0.50", "2026-11-01T10:00:00Z"),
            op("sell-1", null, OperationType.SELL, "500", "2026-11-02T10:00:00Z"),
            op("fee-2", "sell-1", OperationType.BROKER_FEE, "-0.25", "2026-11-02T10:00:00Z"),
            op("old-buy", null, OperationType.BUY, "-10000", "2026-08-10T12:00:00Z"),
            op("old-fee", "old-buy", OperationType.BROKER_FEE, "-50", "2026-08-10T12:00:00Z"),
            op("orphan", "missing-trade", OperationType.BROKER_FEE, "-7", "2026-11-03T10:00:00Z"),
            op("cancelled-fee", "buy-1", OperationType.BROKER_FEE, "-9", "2026-11-03T10:00:00Z", OperationState.CANCELED),
        )

        val stats = CommissionCalculator.of(operations, mapOf(uid to instrument), now)!!

        // 0.50 + 0.25 = 0.75 ₽; 1,000 + 500 = 1,500 ₽; rate = 0.0005.
        stats.days shouldBe 90
        stats.fees shouldBe Money.of("0.75", CurrencyCode.RUB)
        stats.tradeVolume shouldBe Money.of("1500", CurrencyCode.RUB)
        stats.rate shouldBe Ratio(BigDecimal("0.0005"))
        stats.byType shouldBe mapOf(InstrumentType.SHARE to Ratio(BigDecimal("0.0005")))
    }

    @Test
    fun `missing linked trades and foreign currency fees contribute nothing`() {
        val foreignFee = Operation(
            "foreign-fee", 1, "absent", Instant.parse("2026-11-01T10:00:00Z"), OperationType.BROKER_FEE,
            "BROKER_FEE", OperationState.EXECUTED, uid, BigDecimal.ONE, null,
            Money.of("-1", CurrencyCode.USD),
        )
        CommissionCalculator.of(listOf(foreignFee), mapOf(uid to instrument), now) shouldBe null
    }
}
