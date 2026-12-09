package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import io.grpc.Channel
import io.grpc.StatusRuntimeException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.logging.Logger
import ru.enzolu.invest.domain.digest.MarketSession
import ru.enzolu.invest.domain.port.TradingCalendar
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.TradingDay
import ru.tinkoff.piapi.contract.v1.TradingSchedulesRequest

/** Read-only MOEX calendar backed by T-Invest TradingSchedules. */
class TinvestTradingCalendar(channel: Channel) : TradingCalendar {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun session(date: LocalDate): MarketSession {
        val request = TradingSchedulesRequest.newBuilder()
            .setExchange(MOEX)
            // The API rejects a same-day start before UTC midnight (error 30003).
            .setFrom(date.atStartOfDay(ZoneOffset.UTC).toInstant().toTimestamp())
            .setTo(date.plusDays(1).atStartOfDay(MOSCOW).toInstant().toTimestamp())
            .build()
        val response = try {
            instruments.withDeadlineAfter(DEADLINE_SECONDS, TimeUnit.SECONDS).tradingSchedules(request)
        } catch (e: StatusRuntimeException) {
            LOG.warning("Trading calendar RPC failed: ${e.status.code}")
            return MarketSession.Unknown
        }

        val schedules = response.exchangesList.filter { it.exchange == MOEX }
        if (schedules.size != 1) return MarketSession.Unknown
        val dayRows = schedules.single().daysList
        val matchingDays = mutableListOf<TradingDay>()
        for (row in dayRows) {
            if (!row.hasDate()) continue
            val rowDate = row.date.safeInstant()?.moscowDate() ?: return MarketSession.Unknown
            if (rowDate == date) matchingDays += row
        }
        if (matchingDays.size != 1) return MarketSession.Unknown
        val row = matchingDays.single()
        if (!row.isTradingDay) return MarketSession.Closed

        val start = row.timestamp(date) { hasStartTime() to startTime }
            ?: return MarketSession.Unknown
        val end = row.timestamp(date) { hasEndTime() to endTime }
            ?: return MarketSession.Unknown
        if (start >= end) return MarketSession.Unknown

        val auctionEnd = if (row.hasClosingAuctionEndTime()) {
            row.closingAuctionEndTime.safeInstant()?.takeIf { it.moscowDate() == date && it >= end }
                ?: return MarketSession.Unknown
        } else null
        return MarketSession.Trading(maxOf(end, auctionEnd ?: end))
    }

    private fun TradingDay.timestamp(date: LocalDate, accessor: TradingDay.() -> Pair<Boolean, Timestamp>): Instant? {
        val (present, timestamp) = accessor()
        if (!present) return null
        return timestamp.safeInstant()?.takeIf { it.moscowDate() == date }
    }

    private fun Timestamp.safeInstant(): Instant? = runCatching {
        if (nanos !in 0..999_999_999) return null
        Instant.ofEpochSecond(seconds, nanos.toLong())
    }.getOrNull()

    private fun Instant.toTimestamp(): Timestamp = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()

    private companion object {
        const val MOEX = "MOEX"
        const val DEADLINE_SECONDS = 5L
        val LOG: Logger = Logger.getLogger(TinvestTradingCalendar::class.java.name)
    }
}
