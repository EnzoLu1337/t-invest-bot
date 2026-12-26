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
    /** INPUT plus cash moved in from another account (INP_MULTI). */
    val deposits: Money,
    /** OUTPUT plus cash moved out to another account (OUT_MULTI). */
    val withdrawals: Money,
    val coupons: Money,
    val dividends: Money,
    /** Amortizations and full repayments of bonds. */
    val principalRepaid: Money,
    val fees: Money,
    val taxes: Money,
    /** Operation types mapped to OTHER (margin fees, variation margin and similar), except INP_MULTI and OUT_MULTI. */
    val other: Money,
    /** EXECUTED operations in other currencies, not included in the totals. */
    val otherCurrencyCount: Int,
)

/** Income, costs and external flows from the operation history (spec §7.4). EXECUTED operations only. */
object OperationLedger {
    private val EXTERNAL = setOf(OperationType.INPUT, OperationType.OUTPUT)
    private val TRADES = setOf(OperationType.BUY, OperationType.SELL)

    /**
     * Raw T-API types of cash moved in from / out to another account. The broker mapping stores them as OTHER and
     * stored operations are not re-synced, so the ledger counts them by raw type.
     */
    private val TRANSFERS = mapOf(
        "OPERATION_TYPE_INP_MULTI" to OperationType.INPUT,
        "OPERATION_TYPE_OUT_MULTI" to OperationType.OUTPUT,
    )

    /** [Operation.type], with cash moved between accounts counted as INPUT or OUTPUT. */
    private fun Operation.ledgerType(): OperationType = TRANSFERS[rawType] ?: type

    fun isExternal(op: Operation): Boolean = op.state == OperationState.EXECUTED && op.ledgerType() in EXTERNAL

    /** The caller limits the ledger to payments reflected in the observed closing value. */
    fun hasUnpricedExternalFlow(operations: List<Operation>, currency: CurrencyCode): Boolean =
        operations.any { isExternal(it) && it.amount.currency != currency && !it.amount.isZero() }

    fun summarize(operations: List<Operation>, currency: CurrencyCode, from: Instant? = null): CashFlowSummary {
        val executed = operations.filter { it.state == OperationState.EXECUTED && (from == null || it.ts >= from) }
        val (same, foreign) = executed.partition { it.amount.currency == currency }
        fun total(vararg types: OperationType) =
            same.filter { it.ledgerType() in types }.map { it.amount }.sum(currency)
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

    /** Deposits (positive) and withdrawals (negative) per Moscow date, cash moved between accounts included. */
    fun externalFlowsByDate(operations: List<Operation>, currency: CurrencyCode): Map<LocalDate, BigDecimal> =
        operations
            .filter {
                isExternal(it) && it.amount.currency == currency
            }
            .groupBy { it.ts.moscowDate() }
            .mapValues { (_, ops) -> ops.fold(BigDecimal.ZERO) { acc, op -> acc + op.amount.amount } }

    /**
     * XIRR flows from the investor's side (deposits negative, withdrawals positive) dated on or before [finalDate],
     * plus [finalValue] on [finalDate]. Later flows are left out: [finalValue] does not include them.
     */
    fun xirrFlows(operations: List<Operation>, finalValue: Money, finalDate: LocalDate): List<DatedAmount> =
        externalFlowsByDate(operations, finalValue.currency)
            .filterKeys { it <= finalDate }
            .map { (date, amount) -> DatedAmount(date, amount.negate()) }
            .sortedBy { it.date } + DatedAmount(finalDate, finalValue.amount)
}
