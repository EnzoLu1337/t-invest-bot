package ru.enzolu.invest.broker.tinvest

import java.time.Instant
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.portfolio.normalizeQuantity
import ru.enzolu.invest.domain.time.moscowDate
import ru.tinkoff.piapi.contract.v1.PortfolioPosition
import ru.tinkoff.piapi.contract.v1.PortfolioResponse

private const val CURRENCY_INSTRUMENT_TYPE = "currency"

internal fun PortfolioResponse.toSnapshot(accountId: Long, takenAt: Instant): PortfolioSnapshot {
    val zero = Money.zero(CurrencyCode.RUB)
    return PortfolioSnapshot(
        accountId = accountId,
        tradingDate = takenAt.moscowDate(),
        takenAt = takenAt,
        totalValue = totalAmountPortfolio.toMoneyOrNull() ?: zero,
        cash = totalAmountCurrencies.toMoneyOrNull() ?: zero,
        positions = positionsList.filter { it.instrumentType != CURRENCY_INSTRUMENT_TYPE }.map { it.toPosition() },
    )
}

internal fun PortfolioPosition.toPosition(): Position {
    val pieces = quantity.toDecimal().normalizeQuantity()
    val price = currentPrice.toMoneyOrNull()
    val average = averagePositionPrice.toMoneyOrNull()
    val currency = price?.currency ?: average?.currency ?: CurrencyCode.RUB
    return Position(
        instrumentUid = InstrumentUid(instrumentUid),
        quantity = pieces,
        marketValue = price?.times(pieces) ?: Money.zero(currency),
        currentPrice = price,
        averagePrice = average,
        accruedInterest = currentNkd.toMoneyOrNull()?.takeUnless { it.isZero() }?.times(pieces),
        expectedYield = Money(expectedYield.toDecimal(), currency),
    )
}
