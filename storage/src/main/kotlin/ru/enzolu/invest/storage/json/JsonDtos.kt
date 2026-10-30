package ru.enzolu.invest.storage.json

import java.math.BigDecimal
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.portfolio.normalizeQuantity

/** JSON used for jsonb columns. Decimals are strings to keep exact values. */
internal val storageJson = Json { ignoreUnknownKeys = true }

@Serializable
internal data class MoneyJson(val amount: String, val currency: String)

@Serializable
internal data class PositionJson(
    val instrumentUid: String,
    val quantity: String,
    val marketValue: MoneyJson,
    val currentPrice: MoneyJson? = null,
    val averagePrice: MoneyJson? = null,
    val accruedInterest: MoneyJson? = null,
    val expectedYield: MoneyJson? = null,
)

internal fun Money.toJson() = MoneyJson(amount.toPlainString(), currency.code)

internal fun MoneyJson.toDomain() = Money(BigDecimal(amount), CurrencyCode(currency))

internal fun Position.toJson() = PositionJson(
    instrumentUid = instrumentUid.value,
    quantity = quantity.toPlainString(),
    marketValue = marketValue.toJson(),
    currentPrice = currentPrice?.toJson(),
    averagePrice = averagePrice?.toJson(),
    accruedInterest = accruedInterest?.toJson(),
    expectedYield = expectedYield?.toJson(),
)

internal fun PositionJson.toDomain() = Position(
    instrumentUid = InstrumentUid(instrumentUid),
    quantity = BigDecimal(quantity).normalizeQuantity(),
    marketValue = marketValue.toDomain(),
    currentPrice = currentPrice?.toDomain(),
    averagePrice = averagePrice?.toDomain(),
    accruedInterest = accruedInterest?.toDomain(),
    expectedYield = expectedYield?.toDomain(),
)
