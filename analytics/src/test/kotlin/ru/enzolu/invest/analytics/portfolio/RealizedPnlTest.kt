package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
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
        quantity: String?,
        amount: String,
        day: Int,
        state: OperationState = OperationState.EXECUTED,
        rawType: String = "OPERATION_TYPE_$type",
    ) = Operation(
        "op-${nextId++}", 1, null, Instant.parse("2026-03-01T10:00:00Z").plusSeconds(day * 86_400L), type,
        rawType, state, uid, quantity?.let(::BigDecimal), null, rub(amount),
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

        // 1950 − (10 × 100 + 5 × 120); gazp is an open short and held an open long: nothing realized yet
        report.byInstrument shouldContainExactly listOf(RealizedPnl(sber, rub("350")))
        report.total shouldBe rub("350")
        report.unmatched.shouldBeEmpty()
    }

    @Test
    fun `a sale beyond the long lots opens a short lot that a later buy closes`() {
        val operations = listOf(
            trade(sber, OperationType.BUY, "1", "-100", day = 1),
            trade(sber, OperationType.SELL, "1", "110", day = 2),
            trade(sber, OperationType.SELL, "1", "120", day = 3),
            trade(sber, OperationType.BUY, "1", "-115", day = 4),
        )

        val report = RealizedPnlCalculator.of(operations, setOf(sber), CurrencyCode.RUB)

        // (110 − 100) on the long round trip + (120 − 115) on the short
        report.byInstrument shouldContainExactly listOf(RealizedPnl(sber, rub("15")))
        report.total shouldBe rub("15")
        report.unmatched.shouldBeEmpty()
    }

    @Test
    fun `a short sale is realized when a later buy covers it`() {
        val operations = listOf(
            trade(gazp, OperationType.SELL, "10", "1000", day = 1),
            trade(gazp, OperationType.BUY, "10", "-900", day = 2),
        )

        RealizedPnlCalculator.of(operations, setOf(gazp), CurrencyCode.RUB) shouldBe
            RealizedReport(rub("100"), listOf(RealizedPnl(gazp, rub("100"))), emptyList())
    }

    @Test
    fun `a trade beyond the open lots of the other side opens a lot with the rest`() {
        val operations = listOf(
            trade(sber, OperationType.BUY, "5", "-500", day = 1),
            trade(sber, OperationType.SELL, "10", "1100", day = 2),
            trade(sber, OperationType.BUY, "15", "-1350", day = 3),
            trade(sber, OperationType.SELL, "10", "950", day = 4),
        )

        // 5 × (110 − 100) long, then 5 × (110 − 90) short, then 10 × (95 − 90) long
        RealizedPnlCalculator.of(operations, setOf(sber), CurrencyCode.RUB).total shouldBe rub("200")
    }

    @Test
    fun `a trade without a quantity leaves its instrument unmatched`() {
        val operations = listOf(
            trade(sber, OperationType.BUY, "10", "-1000", day = 1),
            trade(sber, OperationType.SELL, null, "1100", day = 2),
            trade(gazp, OperationType.BUY, "1", "-100", day = 1),
            trade(gazp, OperationType.SELL, "1", "110", day = 2),
        )

        val report = RealizedPnlCalculator.of(operations, setOf(sber, gazp), CurrencyCode.RUB)

        report.byInstrument shouldContainExactly listOf(RealizedPnl(gazp, rub("10")))
        report.unmatched shouldContainExactly listOf(sber)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "OPERATION_TYPE_TRANS_BS_BS", "OPERATION_TYPE_TRANS_IIS_BS", "OPERATION_TYPE_INPUT_SECURITIES",
            "OPERATION_TYPE_OUTPUT_SECURITIES",
        ],
    )
    fun `shares moved by a securities transfer leave their instrument unmatched`(rawType: String) {
        val operations = listOf(
            trade(sber, OperationType.OTHER, "10", "0", day = 1, rawType = rawType),
            trade(sber, OperationType.SELL, "10", "1000", day = 2),
            trade(sber, OperationType.BUY, "10", "-1200", day = 3),
        )

        RealizedPnlCalculator.of(operations, setOf(sber), CurrencyCode.RUB) shouldBe
            RealizedReport(rub("0"), emptyList(), listOf(sber))
    }

    @Test
    fun `no trades give a zero total`() {
        RealizedPnlCalculator.of(emptyList(), setOf(sber), CurrencyCode.RUB) shouldBe
            RealizedReport(rub("0"), emptyList(), emptyList())
    }
}
