package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.returns.DatedAmount
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

class OperationLedgerTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private var nextId = 0

    private fun op(
        type: OperationType,
        amount: Money,
        ts: String = "2026-03-01T10:00:00Z",
        state: OperationState = OperationState.EXECUTED,
        rawType: String = "OPERATION_TYPE_$type",
    ) = Operation("op-${nextId++}", 1, null, Instant.parse(ts), type, rawType, state, null, null, null, amount)

    private val operations = listOf(
        op(OperationType.INPUT, rub("1000"), ts = "2025-01-01T10:00:00Z"),
        op(OperationType.OUTPUT, rub("-200"), ts = "2025-07-01T22:00:00Z"),
        op(OperationType.COUPON, rub("30")),
        op(OperationType.DIVIDEND, rub("50")),
        op(OperationType.AMORTIZATION, rub("171.22")),
        op(OperationType.REPAYMENT, rub("3000")),
        op(OperationType.BROKER_FEE, rub("-5")),
        op(OperationType.TAX, rub("-7")),
        op(OperationType.TAX, rub("2"), rawType = "OPERATION_TYPE_TAX_CORRECTION"),
        op(OperationType.OTHER, rub("-10"), rawType = "OPERATION_TYPE_MARGIN_FEE"),
        op(OperationType.BUY, rub("-500")),
        op(OperationType.INPUT, rub("999"), state = OperationState.CANCELED),
        op(OperationType.INPUT, rub("888"), state = OperationState.PROGRESS),
        op(OperationType.DIVIDEND, Money.of("1", CurrencyCode.USD)),
    )

    @Test
    fun `only nonzero executed external payments require a known currency equivalent`() {
        val usd = CurrencyCode.USD
        val rub = CurrencyCode.RUB
        for (movement in listOf(
            op(OperationType.INPUT, Money.of("1", usd)),
            op(OperationType.OUTPUT, Money.of("-1", usd)),
            op(OperationType.OTHER, Money.of("1", usd), rawType = "OPERATION_TYPE_INP_MULTI"),
            op(OperationType.OTHER, Money.of("-1", usd), rawType = "OPERATION_TYPE_OUT_MULTI"),
        )) {
            OperationLedger.hasUnpricedExternalFlow(listOf(movement), rub) shouldBe true
            OperationLedger.hasUnpricedExternalFlow(listOf(movement), usd) shouldBe false
            OperationLedger.hasUnpricedExternalFlow(listOf(movement.copy(amount = Money.zero(usd)),
                movement.copy(state = OperationState.CANCELED), movement.copy(state = OperationState.PROGRESS)), rub) shouldBe false
        }
        OperationLedger.hasUnpricedExternalFlow(operations, rub) shouldBe false
    }

    @Test
    fun `summarizes executed operations by kind`() {
        OperationLedger.summarize(operations, CurrencyCode.RUB) shouldBe CashFlowSummary(
            deposits = rub("1000"), withdrawals = rub("-200"), coupons = rub("30"), dividends = rub("50"),
            principalRepaid = rub("3171.22"), fees = rub("-5"), taxes = rub("-5"), other = rub("-10"),
            otherCurrencyCount = 1,
        )
    }

    @Test
    fun `summary from a date skips earlier operations`() {
        val summary = OperationLedger.summarize(operations, CurrencyCode.RUB, from = Instant.parse("2026-01-01T00:00:00Z"))

        summary.deposits shouldBe rub("0")
        summary.withdrawals shouldBe rub("0")
        summary.coupons shouldBe rub("30")
    }

    @Test
    fun `external flows are grouped by Moscow date`() {
        OperationLedger.externalFlowsByDate(operations, CurrencyCode.RUB) shouldBe mapOf(
            LocalDate.parse("2025-01-01") to BigDecimal("1000.000000000"),
            LocalDate.parse("2025-07-02") to BigDecimal("-200.000000000"),
        )
    }

    @Test
    fun `cash moved from or to another account counts as a deposit or a withdrawal`() {
        val transfers = listOf(
            op(OperationType.OTHER, rub("300"), ts = "2025-03-01T10:00:00Z", rawType = "OPERATION_TYPE_INP_MULTI"),
            op(OperationType.OTHER, rub("-100"), ts = "2025-04-01T10:00:00Z", rawType = "OPERATION_TYPE_OUT_MULTI"),
            op(OperationType.OTHER, rub("-10"), rawType = "OPERATION_TYPE_MARGIN_FEE"),
        )

        val summary = OperationLedger.summarize(transfers, CurrencyCode.RUB)

        summary.deposits shouldBe rub("300")
        summary.withdrawals shouldBe rub("-100")
        summary.other shouldBe rub("-10")
        OperationLedger.externalFlowsByDate(transfers, CurrencyCode.RUB) shouldBe mapOf(
            LocalDate.parse("2025-03-01") to BigDecimal("300.000000000"),
            LocalDate.parse("2025-04-01") to BigDecimal("-100.000000000"),
        )
        OperationLedger.xirrFlows(transfers, rub("250"), LocalDate.parse("2026-01-01")) shouldContainExactly listOf(
            DatedAmount(LocalDate.parse("2025-03-01"), BigDecimal("-300.000000000")),
            DatedAmount(LocalDate.parse("2025-04-01"), BigDecimal("100.000000000")),
            DatedAmount(LocalDate.parse("2026-01-01"), BigDecimal("250.000000000")),
        )
    }

    @Test
    fun `XIRR flows take the investor's side and end with the final value`() {
        OperationLedger.xirrFlows(operations, rub("1000"), LocalDate.parse("2026-01-01")) shouldContainExactly listOf(
            DatedAmount(LocalDate.parse("2025-01-01"), BigDecimal("-1000.000000000")),
            DatedAmount(LocalDate.parse("2025-07-02"), BigDecimal("200.000000000")),
            DatedAmount(LocalDate.parse("2026-01-01"), BigDecimal("1000.000000000")),
        )
    }

    @Test
    fun `XIRR flows keep flows up to the final date only`() {
        val deposits = listOf(
            op(OperationType.INPUT, rub("1000"), ts = "2025-01-01T10:00:00Z"),
            op(OperationType.INPUT, rub("200"), ts = "2026-01-01T10:00:00Z"),
            op(OperationType.INPUT, rub("500"), ts = "2026-01-05T10:00:00Z"),
        )

        OperationLedger.xirrFlows(deposits, rub("1100"), LocalDate.parse("2026-01-01")) shouldContainExactly listOf(
            DatedAmount(LocalDate.parse("2025-01-01"), BigDecimal("-1000.000000000")),
            DatedAmount(LocalDate.parse("2026-01-01"), BigDecimal("-200.000000000")),
            DatedAmount(LocalDate.parse("2026-01-01"), BigDecimal("1100.000000000")),
        )
    }
}
