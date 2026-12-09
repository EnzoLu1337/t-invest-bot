package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.MarketSession
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.TradingDay
import ru.tinkoff.piapi.contract.v1.TradingSchedule
import ru.tinkoff.piapi.contract.v1.TradingSchedulesRequest
import ru.tinkoff.piapi.contract.v1.TradingSchedulesResponse

class TinvestTradingCalendarTest {
    private val date = LocalDate.parse("2026-12-08")
    private val service = CalendarService()
    private lateinit var server: io.grpc.Server
    private lateinit var channel: io.grpc.ManagedChannel
    private lateinit var calendar: TinvestTradingCalendar

    @BeforeEach
    fun startServer() {
        val name = InProcessServerBuilder.generateName()
        server = InProcessServerBuilder.forName(name).directExecutor().addService(service).build().start()
        channel = InProcessChannelBuilder.forName(name).directExecutor().build()
        calendar = TinvestTradingCalendar(channel)
    }

    @AfterEach
    fun stopServer() {
        channel.shutdownNow()
        server.shutdownNow()
    }

    @Test
    fun `uses one MOEX date window and main close rather than evening end`() {
        service.response = response(day(date, end = "2026-12-08T15:40:00Z", auctionEnd = "2026-12-08T15:50:00Z",
            eveningEnd = "2026-12-08T20:50:00Z"))

        calendar.session(date) shouldBe MarketSession.Trading(Instant.parse("2026-12-08T15:50:00Z"))

        service.calls shouldBe 1
        service.request?.exchange shouldBe "MOEX"
        service.request?.from?.seconds shouldBe Instant.parse("2026-12-07T21:00:00Z").epochSecond
        service.request?.to?.seconds shouldBe Instant.parse("2026-12-08T21:00:00Z").epochSecond
    }

    @Test
    fun `closed holiday is closed without requiring session times`() {
        service.response = response(day(date, isTrading = false))

        calendar.session(date) shouldBe MarketSession.Closed
    }

    @Test
    fun `short session returns its earlier main close`() {
        service.response = response(day(date, end = "2026-12-08T11:00:00Z"))

        calendar.session(date) shouldBe MarketSession.Trading(Instant.parse("2026-12-08T11:00:00Z"))
    }

    @Test
    fun `duplicate or absent MOEX schedule is unknown`() {
        service.response = TradingSchedulesResponse.newBuilder()
            .addExchanges(schedule("MOEX", day(date)))
            .addExchanges(schedule("MOEX", day(date)))
            .build()
        calendar.session(date) shouldBe MarketSession.Unknown

        service.response = TradingSchedulesResponse.newBuilder().addExchanges(schedule("MOEX", day(date.plusDays(1)))).build()
        calendar.session(date) shouldBe MarketSession.Unknown

        service.response = TradingSchedulesResponse.newBuilder().addExchanges(schedule("TQBR", day(date))).build()
        calendar.session(date) shouldBe MarketSession.Unknown

        service.response = responseWithDays(day(date), day(date))
        calendar.session(date) shouldBe MarketSession.Unknown
    }

    @Test
    fun `missing end and inconsistent session times are unknown`() {
        service.response = response(day(date, end = null))
        calendar.session(date) shouldBe MarketSession.Unknown

        service.response = response(day(date, start = "2026-12-08T15:00:00Z", end = "2026-12-08T14:00:00Z"))
        calendar.session(date) shouldBe MarketSession.Unknown

        service.response = response(day(date, auctionEnd = "2026-12-07T20:00:00Z"))
        calendar.session(date) shouldBe MarketSession.Unknown
    }

    @Test
    fun `schedule RPC error fails closed`() {
        service.failure = Status.UNAVAILABLE

        calendar.session(date) shouldBe MarketSession.Unknown
        service.calls shouldBe 1
    }

    private class CalendarService : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
        var response: TradingSchedulesResponse = TradingSchedulesResponse.getDefaultInstance()
        var failure: Status? = null
        var calls = 0
        var request: TradingSchedulesRequest? = null

        override fun tradingSchedules(request: TradingSchedulesRequest, responseObserver: StreamObserver<TradingSchedulesResponse>) {
            calls++
            this.request = request
            val failed = failure
            if (failed != null) {
                responseObserver.onError(failed.asRuntimeException())
            } else {
                responseObserver.onNext(response)
                responseObserver.onCompleted()
            }
        }
    }

    private fun response(day: TradingDay) = TradingSchedulesResponse.newBuilder().addExchanges(schedule("MOEX", day)).build()

    private fun responseWithDays(vararg days: TradingDay) =
        TradingSchedulesResponse.newBuilder().addExchanges(schedule("MOEX", *days)).build()

    private fun schedule(exchange: String, vararg days: TradingDay) = TradingSchedule.newBuilder()
        .setExchange(exchange).addAllDays(days.toList()).build()

    private fun day(
        date: LocalDate,
        isTrading: Boolean = true,
        start: String? = "2026-12-08T07:00:00Z",
        end: String? = "2026-12-08T15:40:00Z",
        auctionEnd: String? = null,
        eveningEnd: String? = null,
    ): TradingDay = TradingDay.newBuilder()
        .setDate(date.atStartOfDay(ru.enzolu.invest.domain.time.MOSCOW).toInstant().timestamp())
        .setIsTradingDay(isTrading)
        .also { builder ->
            start?.let { builder.setStartTime(it.timestamp()) }
            end?.let { builder.setEndTime(it.timestamp()) }
            auctionEnd?.let { builder.setClosingAuctionEndTime(it.timestamp()) }
            eveningEnd?.let { builder.setEveningEndTime(it.timestamp()) }
        }.build()

    private fun String.timestamp() = Instant.parse(this).timestamp()
    private fun Instant.timestamp() = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()
}
