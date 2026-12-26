package ru.enzolu.invest.analytics.portfolio

import java.time.LocalDate
import ru.enzolu.invest.analytics.corporate.DIVIDEND_TRANSFER
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.time.moscowDate

data class MovementGap(
    val category: String,
    val from: LocalDate,
    val through: LocalDate,
    val currency: CurrencyCode,
    val count: Int,
    val uid: InstrumentUid? = null,
)

internal const val MARGIN = "OPERATION_TYPE_MARGIN_FEE"
internal const val SERVICE = "OPERATION_TYPE_SERVICE_FEE"

internal enum class MovementKind { EXTERNAL, PAYOUT_OR_COST, TRANSFER, VARIATION_MARGIN, TRADE, PRINCIPAL, EXPIRY, UNKNOWN }

internal fun Operation.movementKind(): MovementKind = when {
    rawType == DIVIDEND_TRANSFER -> MovementKind.TRANSFER
    OperationLedger.isExternal(this) -> MovementKind.EXTERNAL
    isTrade() -> MovementKind.TRADE
    type == OperationType.REPAYMENT || type == OperationType.AMORTIZATION -> MovementKind.PRINCIPAL
    type != OperationType.OTHER -> MovementKind.PAYOUT_OR_COST
    else -> when (rawType) {
        MARGIN, SERVICE -> MovementKind.PAYOUT_OR_COST
        "OPERATION_TYPE_ACCRUING_VARMARGIN", "OPERATION_TYPE_WRITING_OFF_VARMARGIN" -> MovementKind.VARIATION_MARGIN
        "OPERATION_TYPE_OPTION_EXPIRATION" -> MovementKind.EXPIRY
        else -> MovementKind.UNKNOWN
    }
}

/** Classify after account, execution state and observation cutoff filtering. */
internal class PeriodMovement(val operation: Operation) {
    val kind = operation.movementKind()
    val day = operation.ts.moscowDate()
    val gap = when (kind) {
        // A delivery or matching cash amount cannot prove the premium and exercise basis.
        MovementKind.EXPIRY -> "OPTION_EXPIRATION"
        MovementKind.UNKNOWN -> "OTHER"
        MovementKind.PRINCIPAL -> if (operation.instrumentUid == null) "UNIDENTIFIED_PRINCIPAL" else null
        MovementKind.TRADE -> if (operation.instrumentUid == null) "UNIDENTIFIED_TRADE" else null
        else -> null
    }
}

internal fun List<PeriodMovement>.gaps(): List<MovementGap> = filter { it.gap != null }
    .groupBy { Triple(requireNotNull(it.gap), it.operation.amount.currency, it.operation.instrumentUid) }
    .map { (key, rows) -> MovementGap(key.first, rows.minOf { it.day }, rows.maxOf { it.day }, key.second, rows.size, key.third) }

internal fun snapshotResult(open: Money?, close: Money?, flow: Money?): Money? {
    if (open == null || close == null || flow == null) return null
    if (open.currency != close.currency || open.currency != flow.currency) return null
    return close - open - flow
}
