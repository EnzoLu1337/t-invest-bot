package ru.enzolu.invest.domain.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money

enum class AccountKind { REAL, SANDBOX_SHADOW, SANDBOX_AUTO }

enum class BrokerAccountType { BROKERAGE, IIS, INVEST_BOX, DFA, OTHER }

data class Account(
    /** Database id; null until persisted. */
    val id: Long?,
    val brokerAccountId: String,
    val kind: AccountKind,
    val name: String,
    val active: Boolean,
    val brokerType: BrokerAccountType = BrokerAccountType.OTHER,
)

/**
 * One holding as reported by the broker, in the instrument's currency. [currentPrice] and [averagePrice] are per
 * unit; [marketValue] (quantity × current price, clean for bonds), [accruedInterest] and [expectedYield] are for
 * the whole position. [quantity] is normalized (see [normalizeQuantity]).
 */
data class Position(
    val instrumentUid: InstrumentUid,
    val quantity: BigDecimal,
    val marketValue: Money,
    val currentPrice: Money?,
    val averagePrice: Money?,
    val accruedInterest: Money?,
    val expectedYield: Money?,
) {
    init {
        requireNormalizedQuantity(quantity)
    }
}

/** Portfolio state of one account on one trading date; at most one snapshot per account and date. */
data class PortfolioSnapshot(
    val accountId: Long,
    val tradingDate: LocalDate,
    val takenAt: Instant,
    /** Total value in the base currency (RUB); may contain a legacy fallback. */
    val totalValue: Money,
    /** Cash in the base currency (RUB); may contain a legacy fallback. */
    val cash: Money,
    val positions: List<Position>,
    val totalValueObserved: Boolean = true,
    val cashObserved: Boolean = true,
    /** The operation window through takenAt was successfully replaced. */
    val operationsSynced: Boolean = false,
) {
    val observedTotalValue: Money? get() = totalValue.takeIf { totalValueObserved }
    val observedCash: Money? get() = cash.takeIf { cashObserved }
}
