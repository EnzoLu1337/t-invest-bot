package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType

data class CommissionStats(val days: Int, val fees: Money, val tradeVolume: Money, val rate: Ratio,
                           val byType: Map<InstrumentType, Ratio>)

object CommissionCalculator {
    fun of(operations: List<Operation>, instruments: Map<InstrumentUid, Instrument>, now: Instant,
           days: Int = 90): CommissionStats? {
        require(days > 0) { "days must be positive" }
        val from = now.minusSeconds(days.toLong() * 24 * 60 * 60)
        val trades = operations.asSequence().filter {
            it.state == OperationState.EXECUTED && it.type in setOf(OperationType.BUY, OperationType.SELL) &&
                it.amount.currency == CurrencyCode.RUB && it.brokerOpId.isNotBlank()
        }.associateBy { it.accountId to it.brokerOpId }
        val linked = operations.asSequence().filter {
            it.state == OperationState.EXECUTED && it.type == OperationType.BROKER_FEE &&
                it.ts > from && it.ts <= now && it.amount.currency == CurrencyCode.RUB
        }.mapNotNull { fee ->
            val trade = fee.parentBrokerOpId?.let { trades[fee.accountId to it] } ?: return@mapNotNull null
            if (trade.amount.amount.signum() == 0) return@mapNotNull null
            Triple(fee, trade, trade.instrumentUid?.let(instruments::get)?.type)
        }.toList()
        if (linked.isEmpty()) return null
        val fees = linked.fold(BigDecimal.ZERO) { sum, (fee, _, _) -> sum + fee.amount.amount.abs() }
        val volume = linked.map { it.second }.distinctBy { it.accountId to it.brokerOpId }
            .fold(BigDecimal.ZERO) { sum, trade -> sum + trade.amount.amount.abs() }
        if (volume.signum() == 0) return null
        val byType = linked.filter { it.third != null }.groupBy { it.third!! }.mapValues { (_, rows) ->
            val typeFees = rows.fold(BigDecimal.ZERO) { sum, row -> sum + row.first.amount.amount.abs() }
            val typeVolume = rows.map { it.second }.distinctBy { it.accountId to it.brokerOpId }
                .fold(BigDecimal.ZERO) { sum, trade -> sum + trade.amount.amount.abs() }
            Ratio(typeFees.divide(typeVolume, Ratio.SCALE, RoundingMode.HALF_EVEN))
        }
        return CommissionStats(days, Money(fees, CurrencyCode.RUB), Money(volume, CurrencyCode.RUB),
            Ratio(fees.divide(volume, Ratio.SCALE, RoundingMode.HALF_EVEN)), byType)
    }
}
