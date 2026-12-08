package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import ru.enzolu.invest.analytics.policy.Holding
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

object PortfolioStates {
    internal fun isEligible(sync: AccountSync): Boolean =
        sync.account.brokerType in setOf(BrokerAccountType.BROKERAGE, BrokerAccountType.IIS) &&
            with(sync.snapshot) { positions.isNotEmpty() || cash.amount.signum() != 0 || totalValue.amount.signum() != 0 }

    fun of(sync: AccountSync, profiles: Map<ru.enzolu.invest.domain.instrument.InstrumentUid, InstrumentProfile>,
           fx: (CurrencyCode) -> FxRate?): Pair<PortfolioState, List<ru.enzolu.invest.domain.instrument.InstrumentUid>> {
        val base = CurrencyCode.RUB
        val unvalued = mutableListOf<ru.enzolu.invest.domain.instrument.InstrumentUid>()
        fun convert(money: Money): Money? = if (money.currency == base) money else
            fx(money.currency)?.takeIf { it.from == money.currency && it.to == base }?.convert(money)
        val holdings = sync.snapshot.positions.mapNotNull { position ->
            val profile = profiles[position.instrumentUid] ?: run { unvalued += position.instrumentUid; return@mapNotNull null }
            val instrument = sync.instruments[position.instrumentUid] ?: run { unvalued += position.instrumentUid; return@mapNotNull null }
            val market = convert(position.marketValue)
            val accrued = position.accruedInterest?.let(::convert)
            val value = when {
                market == null -> null
                position.accruedInterest != null && accrued == null -> null
                accrued != null -> market.amount + accrued.amount
                else -> market.amount
            }
            if (value == null) {
                unvalued += position.instrumentUid
                null
            } else Holding(position.instrumentUid, instrument.type, position.quantity, value, profile)
        }
        val cash = convert(sync.snapshot.cash)?.amount ?: BigDecimal.ZERO
        return PortfolioState(holdings, cash) to unvalued.distinct()
    }
}
