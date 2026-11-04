package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

class RealizedPnlTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val sber = InstrumentUid("sber")
    private val gazp = InstrumentUid("gazp")
    private val held = InstrumentUid("held")
    private val bond = InstrumentUid("bond")

    private var nextId = 0

    private fun trade(
        uid: InstrumentUid,
        type: OperationType,
        quantity: String,
        amount: String,
        day: Int,
        state: OperationState = OperationState.EXECUTED,
    ) = Operation(
        "op-${nextId++}", 1, null, Instant.parse("2026-03-01T10:00:00Z").plusSeconds(day * 86_400L), type,
        "OPERATION_TYPE_$type", state, uid, BigDecimal(quantity), null, rub(amount),
    )

    @Test
    fun `FIFO realized result per instrument`() {
        val operations = listOf(
            trade(sber, OperationType.SELL, "15", "1950", day = 3),
            trade(sber, OperationType.BUY, "10", "-1000", day = 1),
            trade(sber, OperationType.BUY, "10", "-1200", day = 2),
            trade(sber, OperationType.SELL, "5", "999", day = 4, state = OperationState.CANCELED),
            trade(gazp, OperationType.SELL, "5", "500", day = 1),
            trade(held, OperationType.BUY, "1", "-100", day = 1),
            trade(bond, OperationType.SELL, "1", "1000", day = 1),
        )

        val report = RealizedPnlCalculator.of(operations, setOf(sber, gazp, held), CurrencyCode.RUB)

        // 1950 − (10 × 100 + 5 × 120)
        report.byInstrument shouldContainExactly listOf(RealizedPnl(sber, rub("350")))
        report.total shouldBe rub("350")
        report.unmatched shouldContainExactly listOf(gazp)
    }

    @Test
    fun `no trades give a zero total`() {
        RealizedPnlCalculator.of(emptyList(), setOf(sber), CurrencyCode.RUB) shouldBe
            RealizedReport(rub("0"), emptyList(), emptyList())
    }
}
