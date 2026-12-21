package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.ArrayDeque
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/** P&L that can be proven from the broker snapshot and persisted sandbox fills. */
data class ShadowPortfolioPnl(
    val realized: Money?,
    val unrealized: Money?,
    val realizedComplete: Boolean,
    val unrealizedComplete: Boolean,
)

object ShadowPortfolioMetrics {
    fun calculate(snapshot: PortfolioSnapshot?, orders: List<ShadowOrder>): ShadowPortfolioPnl {
        val unrealizedResult = snapshot?.let(::unrealized)
            ?: PnlValue(null, complete = false)
        val realizedResult = realized(orders)
        return ShadowPortfolioPnl(
            realized = realizedResult.value,
            unrealized = unrealizedResult.value,
            realizedComplete = realizedResult.complete,
            unrealizedComplete = unrealizedResult.complete,
        )
    }

    private fun unrealized(snapshot: PortfolioSnapshot): PnlValue {
        if (snapshot.positions.isEmpty()) return PnlValue(Money.zero(CurrencyCode.RUB), complete = true)
        val currency = snapshot.positions.first().marketValue.currency
        if (snapshot.positions.any { it.marketValue.currency != currency || it.averagePrice?.currency != currency }) {
            return PnlValue(null, complete = false)
        }
        val amount = snapshot.positions.fold(BigDecimal.ZERO) { total, position ->
            val average = position.averagePrice ?: return PnlValue(null, complete = false)
            total + position.marketValue.amount - average.amount.multiply(position.quantity)
        }
        return PnlValue(Money(amount, currency), complete = true)
    }

    private fun realized(orders: List<ShadowOrder>): PnlValue {
        if (orders.isEmpty()) return PnlValue(null, complete = false)
        val inventory = linkedMapOf<InstrumentUid, ArrayDeque<CostLot>>()
        var amount = BigDecimal.ZERO
        var complete = true
        var hasSell = false
        orders.sortedBy { it.receivedAt ?: it.createdAt }.forEach { order ->
            if (order.executedLots <= 0) return@forEach
            val executionPrice = order.executedPrice
            if (executionPrice == null) {
                complete = false
                return@forEach
            }
            val units = order.quantityUnits.multiply(order.executedLots.toBigDecimal())
                .divide(order.requestedLots.toBigDecimal(), SCALE, RoundingMode.HALF_EVEN)
            if (units.signum() <= 0) return@forEach
            val lots = inventory.getOrPut(order.instrumentUid) { ArrayDeque() }
            when (order.side) {
                TradeSide.BUY -> lots.addLast(CostLot(units, executionPrice, order.bond))
                TradeSide.SELL -> {
                    hasSell = true
                    var remaining = units
                    while (remaining.signum() > 0 && lots.isNotEmpty()) {
                        val purchase = lots.first()
                        val matched = remaining.min(purchase.units)
                        amount += cashValue(executionPrice, matched, order.bond) -
                            cashValue(purchase.price, matched, purchase.bond)
                        remaining -= matched
                        purchase.units -= matched
                        if (purchase.units.signum() == 0) lots.removeFirst()
                    }
                    if (remaining.signum() > 0) complete = false
                }
            }
        }
        if (!hasSell) return PnlValue(null, complete = false)
        return PnlValue(Money(amount, CurrencyCode.RUB), complete)
    }

    private fun cashValue(price: BigDecimal, units: BigDecimal, bond: Boolean): BigDecimal =
        price.multiply(units).divide(if (bond) HUNDRED else BigDecimal.ONE, SCALE, RoundingMode.HALF_EVEN)

    private data class CostLot(var units: BigDecimal, val price: BigDecimal, val bond: Boolean)
    private data class PnlValue(val value: Money?, val complete: Boolean)

    private const val SCALE = 12
    private val HUNDRED = BigDecimal("100")
}
