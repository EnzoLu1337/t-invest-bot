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
        val realizedResult = realized(snapshot?.accountId, orders)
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

    private fun realized(snapshotAccountId: Long?, orders: List<ShadowOrder>): PnlValue {
        val accountId = snapshotAccountId ?: orders.mapTo(hashSetOf()) { it.accountId }.singleOrNull()
            ?: return PnlValue(null, complete = false)
        val inventory = linkedMapOf<Pair<Long, InstrumentUid>, ArrayDeque<CostLot>>()
        var amount = BigDecimal.ZERO
        var complete = true
        var hasMatch = false
        // An unknown fill also invalidates later FIFO matches for the same instrument and account.
        val unpriced = orders.filter { it.executedLots > 0 &&
            (it.bond || it.executedPrice == null || !it.executedCurrency.equals("RUB", ignoreCase = true))
        }.mapTo(hashSetOf()) { it.accountId to it.instrumentUid }
        orders.sortedBy { it.receivedAt ?: it.createdAt }.forEach { order ->
            if (order.accountId != accountId || order.executedLots <= 0) return@forEach
            val key = order.accountId to order.instrumentUid
            val executionPrice = order.executedPrice
            if (executionPrice == null || key in unpriced) {
                complete = false
                return@forEach
            }
            val units = order.quantityUnits.multiply(order.executedLots.toBigDecimal())
                .divide(order.requestedLots.toBigDecimal(), SCALE, RoundingMode.HALF_EVEN)
            if (units.signum() <= 0) return@forEach
            val lots = inventory.getOrPut(key) { ArrayDeque() }
            when (order.side) {
                TradeSide.BUY -> lots.addLast(CostLot(units, executionPrice))
                TradeSide.SELL -> {
                    var remaining = units
                    while (remaining.signum() > 0 && lots.isNotEmpty()) {
                        hasMatch = true
                        val purchase = lots.first()
                        val matched = remaining.min(purchase.units)
                        amount += (executionPrice - purchase.price) * matched
                        remaining -= matched
                        purchase.units -= matched
                        if (purchase.units.signum() == 0) lots.removeFirst()
                    }
                    if (remaining.signum() > 0) complete = false
                }
            }
        }
        if (!hasMatch) return PnlValue(null, complete = false)
        return PnlValue(Money(amount, CurrencyCode.RUB), complete)
    }

    private data class CostLot(var units: BigDecimal, val price: BigDecimal)
    private data class PnlValue(val value: Money?, val complete: Boolean)

    private const val SCALE = 12
}
