package ru.enzolu.invest.analytics.policy

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

sealed interface Entry {
    data object Now : Entry
    data class Range(val min: BigDecimal, val max: BigDecimal) : Entry {
        init { require(min.signum() > 0 && min <= max) }
    }
    data class Event(val key: String) : Entry {
        init { require(key.isNotBlank()) }
    }
}

/** Main-session data in currency per piece. Never substitute a closing price for missing extrema. */
data class MainSessionRange(
    val uid: InstrumentUid, val endedAt: Instant, val currency: CurrencyCode, val low: BigDecimal, val high: BigDecimal,
) {
    init { require(low.signum() > 0 && low <= high) }
}

data class ConfirmedEvent(val uid: InstrumentUid, val key: String, val at: Instant)

enum class SignalStatus { ACTIVE, TRIGGERED, EXECUTED, CANCELLED, EXPIRED }

data class TrackingResult(
    val status: SignalStatus,
    val triggeredAt: Instant?,
    val closedAt: Instant? = null,
    val nearTrigger: Boolean = false,
    val executedQuantity: BigDecimal? = null,
    val averagePrice: Money? = null,
    val triggerPrice: Money? = null,
)

/** Replay from issue using the current operation window. Broker ids may change on resync. */
data class TrackedTrade(
    val accountId: Long,
    val uid: InstrumentUid,
    val side: TradeSide,
    val issued: Instant,
    val validUntil: LocalDate,
    val currency: CurrencyCode,
    val requestedUnits: BigDecimal,
    val entry: Entry,
    val below: BigDecimal? = null,
    val above: BigDecimal? = null,
    val invalidatingEvents: Set<String> = emptySet(),
) {
    init {
        require(validUntil >= issued.moscowDate())
        require(requestedUnits.signum() > 0)
        require(below == null || below.signum() > 0)
        require(above == null || above.signum() > 0)
        require(below == null || above == null || below < above)
    }

    fun track(
        asOf: Instant, sessions: List<MainSessionRange>, operations: List<Operation>,
        events: List<ConfirmedEvent> = emptyList(),
    ): TrackingResult {
        require(asOf >= issued)
        val expiry = validUntil.plusDays(1).atStartOfDay(MOSCOW).toInstant()
        fun eligible(at: Instant) = at > issued && at <= asOf && at < expiry
        val ranges = sessions.filter {
            it.uid == uid && it.currency == currency && eligible(it.endedAt) && it.endedAt.moscowDate() > issued.moscowDate()
        }.sortedBy { it.endedAt }
        val news = events.filter { it.uid == uid && eligible(it.at) }
        val priceStop = ranges.firstOrNull {
            (below != null && it.low <= below) || (above != null && it.high >= above)
        }?.endedAt
        val eventStop = news.filter { it.key in invalidatingEvents }.minOfOrNull { it.at }
        val stop = listOfNotNull(priceStop, eventStop, expiry).min()
        val hit = when (entry) {
            Entry.Now -> issued
            is Entry.Range -> ranges.firstOrNull { it.low <= entry.max && it.high >= entry.min }?.endedAt
            is Entry.Event -> news.filter { it.key == entry.key }.minOfOrNull { it.at }
        }?.takeIf { it < stop }
        if (hit != null) {
            val kind = if (side == TradeSide.BUY) OperationType.BUY else OperationType.SELL
            val fills = operations.filter {
                it.accountId == accountId && it.instrumentUid == uid && it.state == OperationState.EXECUTED &&
                    it.type == kind && eligible(it.ts) && it.ts >= hit && it.ts < stop &&
                    it.quantity != null && requireNotNull(it.quantity).signum() > 0
            }
            if (fills.isNotEmpty()) {
                var quantity = BigDecimal.ZERO
                var gross: BigDecimal? = BigDecimal.ZERO
                var lastFill = hit
                for (fill in fills.sortedBy { it.ts }) {
                    val matched = minOf(requireNotNull(fill.quantity), requestedUnits - quantity)
                    val price = fill.price?.takeIf { it.currency == currency && it.amount.signum() > 0 }
                    gross = if (price == null) null else gross?.plus(price.amount * matched)
                    quantity += matched
                    lastFill = fill.ts
                    if (quantity >= requestedUnits) break
                }
                val average = gross?.let { Money(it.divide(quantity, Money.SCALE, RoundingMode.HALF_EVEN), currency) }
                return TrackingResult(SignalStatus.EXECUTED, hit, lastFill,
                    executedQuantity = quantity, averagePrice = average)
            }
        }
        if (stop <= asOf) return TrackingResult(
            if (stop == expiry) SignalStatus.EXPIRED else SignalStatus.CANCELLED, hit, stop)
        val latest = ranges.lastOrNull()?.takeIf { it.endedAt.moscowDate() == asOf.moscowDate() }
        val near = latest != null && buildList {
            if (entry is Entry.Range && hit == null) addAll(listOf(entry.min, entry.max))
            below?.let(::add)
            above?.let(::add)
        }.any { level -> latest.low <= level * BigDecimal("1.02") && latest.high >= level * BigDecimal("0.98") }
        return TrackingResult(if (hit == null) SignalStatus.ACTIVE else SignalStatus.TRIGGERED, hit, nearTrigger = near)
    }
}
