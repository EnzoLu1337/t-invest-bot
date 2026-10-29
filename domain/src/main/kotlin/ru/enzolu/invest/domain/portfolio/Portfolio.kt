package ru.enzolu.invest.domain.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money

enum class AccountKind { REAL, SANDBOX_SHADOW, SANDBOX_AUTO }

data class Account(
    /** Database id; null until persisted. */
    val id: Long?,
    val brokerAccountId: String,
    val kind: AccountKind,
    val name: String,
    val active: Boolean,
    /** T-API operations cursor for incremental sync. */
    val operationsCursor: String?,
)

/** One holding as reported by the broker. Monetary values are in the instrument's currency. */
data class Position(
    val instrumentUid: InstrumentUid,
    val quantity: BigDecimal,
    val marketValue: Money,
    val currentPrice: Money?,
    val averagePrice: Money?,
    val accruedInterest: Money?,
    val expectedYield: Money?,
)

/** Portfolio state of one account on one trading date; at most one snapshot per account and date. */
data class PortfolioSnapshot(
    val accountId: Long,
    val tradingDate: LocalDate,
    val takenAt: Instant,
    /** Total value in the base currency (RUB) as reported by the broker. */
    val totalValue: Money,
    /** Cash in the base currency (RUB) as reported by the broker. */
    val cash: Money,
    val positions: List<Position>,
)
