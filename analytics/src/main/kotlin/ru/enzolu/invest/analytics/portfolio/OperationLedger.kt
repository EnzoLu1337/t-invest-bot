package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.returns.DatedAmount
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.time.moscowDate

/** Totals of EXECUTED operations in one currency; amounts keep their recorded sign (outflows negative). */
data class CashFlowSummary(
    val deposits: Money,
    val withdrawals: Money,
    val coupons: Money,
    val dividends: Money,
    /** Amortizations and full repayments of bonds. */
    val principalRepaid: Money,
    val fees: Money,
    val taxes: Money,
    /** Operation types mapped to OTHER (margin fees, variation margin and similar). */
    val other: Money,
    /** EXECUTED operations in other currencies, not included in the totals. */
    val otherCurrencyCount: Int,
)

/** Income, costs and external flows from the operation history (spec §7.4). EXECUTED operations only. */
object OperationLedger {
    private val EXTERNAL = setOf(OperationType.INPUT, OperationType.OUTPUT)
    private val TRADES = setOf(OperationType.BUY, OperationType.SELL)

    fun summarize(operations: List<Operation>, currency: CurrencyCode, from: Instant? = null): CashFlowSummary {
        val executed = operations.filter { it.state == OperationState.EXECUTED && (from == null || it.ts >= from) }
        val (same, foreign) = executed.partition { it.amount.currency == currency }
        fun total(vararg types: OperationType) = same.filter { it.type in types }.map { it.amount }.sum(currency)
        return CashFlowSummary(
            deposits = total(OperationType.INPUT),
            withdrawals = total(OperationType.OUTPUT),
            coupons = total(OperationType.COUPON),
            dividends = total(OperationType.DIVIDEND),
            principalRepaid = total(OperationType.AMORTIZATION, OperationType.REPAYMENT),
            fees = total(OperationType.BROKER_FEE),
            taxes = total(OperationType.TAX),
            other = total(OperationType.OTHER),
            otherCurrencyCount = foreign.count { it.type !in TRADES },
        )
    }

    /** Deposits (positive) and withdrawals (negative) per Moscow date. */
    fun externalFlowsByDate(operations: List<Operation>, currency: CurrencyCode): Map<LocalDate, BigDecimal> =
        operations
            .filter { it.state == OperationState.EXECUTED && it.type in EXTERNAL && it.amount.currency == currency }
            .groupBy { it.ts.moscowDate() }
            .mapValues { (_, ops) -> ops.fold(BigDecimal.ZERO) { acc, op -> acc + op.amount.amount } }

    /** XIRR flows from the investor's side (deposits negative, withdrawals positive) plus [finalValue] on [finalDate]. */
    fun xirrFlows(operations: List<Operation>, finalValue: Money, finalDate: LocalDate): List<DatedAmount> =
        externalFlowsByDate(operations, finalValue.currency)
            .map { (date, amount) -> DatedAmount(date, amount.negate()) }
            .sortedBy { it.date } + DatedAmount(finalDate, finalValue.amount)
}
