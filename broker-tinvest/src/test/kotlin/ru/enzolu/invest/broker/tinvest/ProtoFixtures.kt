package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import java.math.BigDecimal
import java.time.Instant
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.Quotation

fun moneyValue(amount: String, currency: String = "rub"): MoneyValue {
    val (units, nano) = split(BigDecimal(amount))
    return MoneyValue.newBuilder().setUnits(units).setNano(nano).setCurrency(currency).build()
}

fun quotation(amount: String): Quotation {
    val (units, nano) = split(BigDecimal(amount))
    return Quotation.newBuilder().setUnits(units).setNano(nano).build()
}

fun timestamp(iso: String): Timestamp = Instant.parse(iso).let {
    Timestamp.newBuilder().setSeconds(it.epochSecond).setNanos(it.nano).build()
}

/** T-API encoding: integer units plus nanos with the same sign. */
private fun split(value: BigDecimal): Pair<Long, Int> {
    val units = value.toBigInteger().toLong()
    val nano = value.subtract(BigDecimal.valueOf(units)).movePointRight(9).intValueExact()
    return units to nano
}
