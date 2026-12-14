package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import io.grpc.Channel
import io.grpc.Status
import io.grpc.StatusRuntimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.port.CorporateEventsSource
import ru.enzolu.invest.domain.port.CorporateSourceException
import ru.tinkoff.piapi.contract.v1.GetAssetReportsRequest
import ru.tinkoff.piapi.contract.v1.GetDividendsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.MoneyValue

/** Read-only corporate events backed by T-Invest InstrumentsService. */
class TinvestCorporateEvents(channel: Channel) : CorporateEventsSource {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun dividends(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<DividendRow> {
        val deadlineNanos = deadlineNanos(timeout)
        val (from, to) = paddedBounds(window)
        val request = GetDividendsRequest.newBuilder().setInstrumentId(uid.value).setFrom(from).setTo(to).build()
        val response = call(deadlineNanos) { it.getDividends(request) }
        return mapInvalid {
            response.dividendsList.map { x ->
                require(x.hasRecordDate())
                DividendRow(
                    x.recordDate.validatedInstant(),
                    if (x.hasDividendNet()) x.dividendNet.validatedMoney().toMoney() else null,
                    if (x.hasLastBuyDate()) x.lastBuyDate.validatedInstant() else null,
                    if (x.hasPaymentDate()) x.paymentDate.validatedInstant() else null,
                    if (x.hasDeclaredDate()) x.declaredDate.validatedInstant() else null,
                    x.dividendType,
                    if (x.hasClosePrice()) x.closePrice.validatedMoney().toMoney() else null,
                    if (x.hasCreatedAt()) x.createdAt.validatedInstant() else null,
                )
            }.filter { it.day in window }.distinct()
        }
    }

    override fun reports(uid: InstrumentUid, window: EventWindow, timeout: Duration): List<ReportRow> {
        val deadlineNanos = deadlineNanos(timeout)
        val (from, to) = paddedBounds(window)
        val request = GetAssetReportsRequest.newBuilder().setInstrumentId(uid.value).setFrom(from).setTo(to).build()
        val response = call(deadlineNanos) { it.getAssetReports(request) }
        return mapInvalid {
            response.eventsList.map { x ->
                require(x.instrumentId == uid.value && x.hasReportDate())
                ReportRow(
                    x.reportDate.validatedInstant(), x.periodYear, x.periodNum, x.periodType.name,
                    if (x.hasCreatedAt()) x.createdAt.validatedInstant() else null,
                )
            }.filter { it.day in window }.distinct()
        }
    }

    private fun paddedBounds(window: EventWindow): Pair<Timestamp, Timestamp> = try {
        window.from.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toTimestamp() to
            window.through.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toTimestamp()
    } catch (_: RuntimeException) {
        throw CorporateSourceException(CorporateFailure.INVALID)
    }

    private fun deadlineNanos(timeout: Duration): Long {
        require(!timeout.isNegative && !timeout.isZero) { "timeout must be positive" }
        return try {
            timeout.toNanos()
        } catch (_: ArithmeticException) {
            throw IllegalArgumentException("timeout is too large")
        }
    }

    private fun <T> call(deadlineNanos: Long, request: (InstrumentsServiceGrpc.InstrumentsServiceBlockingStub) -> T): T =
        try {
            request(instruments.withDeadlineAfter(deadlineNanos, TimeUnit.NANOSECONDS))
        } catch (e: StatusRuntimeException) {
            val failure = when (e.status.code) {
                Status.Code.UNAUTHENTICATED, Status.Code.PERMISSION_DENIED -> CorporateFailure.AUTH
                Status.Code.RESOURCE_EXHAUSTED -> CorporateFailure.QUOTA
                else -> CorporateFailure.UNAVAILABLE
            }
            throw CorporateSourceException(failure)
        }

    private fun <T> mapInvalid(block: () -> T): T = try {
        block()
    } catch (_: RuntimeException) {
        throw CorporateSourceException(CorporateFailure.INVALID)
    }

    private fun Timestamp.validatedInstant(): Instant {
        require(seconds in MIN_TIMESTAMP_SECONDS..MAX_TIMESTAMP_SECONDS && nanos in 0..999_999_999)
        return toInstant()
    }

    private fun MoneyValue.validatedMoney(): MoneyValue {
        require(currency.isNotBlank())
        require(nano in -999_999_999..999_999_999)
        require(nano == 0 || (nano > 0 && units >= 0) || (nano < 0 && units <= 0))
        return apply { ru.enzolu.invest.domain.money.CurrencyCode.of(currency) }
    }

    private fun Instant.toTimestamp(): Timestamp = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()

    private companion object {
        const val MIN_TIMESTAMP_SECONDS = -62_135_596_800L
        const val MAX_TIMESTAMP_SECONDS = 253_402_300_799L
    }
}
