package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.Quotation

/** T-API decimals are integer units plus nanos (1e-9) carrying the same sign. */
internal fun Quotation.toDecimal(): BigDecimal = decimal(units, nano)

internal fun MoneyValue.toDecimal(): BigDecimal = decimal(units, nano)

/** Null when the broker left the value unset: an unset MoneyValue has an empty currency. */
internal fun MoneyValue.toMoneyOrNull(): Money? =
    if (currency.isBlank()) null else Money(toDecimal(), CurrencyCode.of(currency))

internal fun MoneyValue.toMoney(): Money = requireNotNull(toMoneyOrNull()) { "T-API money value without currency" }

internal fun Timestamp.toInstant(): Instant = Instant.ofEpochSecond(seconds, nanos.toLong())

internal fun Instant.toTimestamp(): Timestamp = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()

private fun decimal(units: Long, nano: Int): BigDecimal = BigDecimal.valueOf(units).add(BigDecimal.valueOf(nano.toLong(), 9))
