package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import io.grpc.ManagedChannel
import io.grpc.Server
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.StreamObserver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateFailure
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.time.moscowDate
import ru.enzolu.invest.domain.port.CorporateSourceException
import ru.tinkoff.piapi.contract.v1.Dividend
import ru.tinkoff.piapi.contract.v1.GetAssetReportsRequest
import ru.tinkoff.piapi.contract.v1.GetAssetReportsResponse
import ru.tinkoff.piapi.contract.v1.GetDividendsRequest
import ru.tinkoff.piapi.contract.v1.GetDividendsResponse
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.MoneyValue

class TinvestCorporateEventsTest {
    @Test
    fun `requests dividends with UTC padded window and preserves missing optional fields`(): Unit = withService { service, channel ->
        val at = Instant.parse("2026-08-10T00:00:00Z")
        val day = at.moscowDate()
        service.dividends = GetDividendsResponse.newBuilder()
            .addDividends(Dividend.newBuilder().setRecordDate(at.toTimestamp()))
            .build()
        val window = EventWindow(day, day)

        val row = TinvestCorporateEvents(channel).dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(2)).single()

        service.dividendRequest?.instrumentId shouldBe "share-a"
        service.dividendRequest?.from?.toInstant() shouldBe at.minusSeconds(86400)
        service.dividendRequest?.to?.toInstant() shouldBe at.plusSeconds(86400)
        row.lastBuy shouldBe null
        row.amount shouldBe null
        row.payment shouldBe null
        row.declared shouldBe null
        row.close shouldBe null
        row.createdAt shouldBe null
        row.day shouldBe day
        service.dividendCalls shouldBe 1
    }

    @Test
    fun `keeps empty result empty and deduplicates exact cancelled dividend rows`(): Unit = withService { service, channel ->
        val at = Instant.parse("2026-08-10T00:00:00Z")
        val window = EventWindow(at.moscowDate(), at.moscowDate())
        val source = TinvestCorporateEvents(channel)

        source.dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(1)) shouldBe emptyList()

        val cancelled = Dividend.newBuilder().setRecordDate(at.toTimestamp()).setDividendType("Cancelled").build()
        service.dividends = GetDividendsResponse.newBuilder().addDividends(cancelled).addDividends(cancelled).build()
        val rows = source.dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(1))

        rows.size shouldBe 1
        rows.single().type shouldBe "Cancelled"
        service.dividendCalls shouldBe 2
    }

    @Test
    fun `rejects event windows that cannot be padded without making an RPC`(): Unit = withService { service, channel ->
        val error = shouldThrow<CorporateSourceException> {
            TinvestCorporateEvents(channel).dividends(
                InstrumentUid("share-a"), EventWindow(LocalDate.MAX, LocalDate.MAX), Duration.ofSeconds(1),
            )
        }

        error.failure shouldBe CorporateFailure.INVALID
        error.cause shouldBe null
        service.dividendCalls shouldBe 0
    }

    @Test
    fun `rejects nonpositive deadline without making an RPC`(): Unit = withService { service, channel ->
        val error = shouldThrow<IllegalArgumentException> {
            TinvestCorporateEvents(channel).dividends(
                InstrumentUid("share-a"), EventWindow(LocalDate.parse("2026-08-10"), LocalDate.parse("2026-08-10")), Duration.ZERO,
            )
        }

        error.cause shouldBe null
        service.dividendCalls shouldBe 0
    }

    @Test
    fun `maps RPC failures to sanitized source failures without retry`(): Unit = withService { service, channel ->
        service.failure = io.grpc.Status.PERMISSION_DENIED.withDescription("sensitive provider detail")

        val error = shouldThrow<CorporateSourceException> {
            TinvestCorporateEvents(channel).dividends(
                InstrumentUid("share-a"), EventWindow(LocalDate.parse("2026-08-10"), LocalDate.parse("2026-08-10")), Duration.ofSeconds(1),
            )
        }

        error.failure shouldBe CorporateFailure.AUTH
        error.cause shouldBe null
        error.message shouldBe "AUTH"
        service.dividendCalls shouldBe 1
    }

    @Test
    fun `maps server RPC failure to unavailable without retaining provider detail`(): Unit = withService { service, channel ->
        service.failure = io.grpc.Status.INTERNAL.withDescription("sensitive provider detail")

        val error = shouldThrow<CorporateSourceException> {
            TinvestCorporateEvents(channel).dividends(
                InstrumentUid("share-a"), EventWindow(LocalDate.parse("2026-08-10"), LocalDate.parse("2026-08-10")), Duration.ofSeconds(1),
            )
        }

        error.failure shouldBe CorporateFailure.UNAVAILABLE
        error.cause shouldBe null
        error.message shouldBe "UNAVAILABLE"
        service.dividendCalls shouldBe 1
    }

    @Test
    fun `maps quota RPC failure without retaining provider detail`(): Unit = withService { service, channel ->
        service.failure = io.grpc.Status.RESOURCE_EXHAUSTED.withDescription("sensitive provider detail")

        val error = shouldThrow<CorporateSourceException> {
            TinvestCorporateEvents(channel).reports(
                InstrumentUid("share-a"), EventWindow(LocalDate.parse("2026-08-10"), LocalDate.parse("2026-08-10")), Duration.ofSeconds(1),
            )
        }

        error.failure shouldBe CorporateFailure.QUOTA
        error.cause shouldBe null
        error.message shouldBe "QUOTA"
        service.reportCalls shouldBe 1
    }

    @Test
    fun `rejects malformed protobuf timestamp and money as invalid`(): Unit = withService { service, channel ->
        val at = Instant.parse("2026-08-10T00:00:00Z")
        val window = EventWindow(at.moscowDate(), at.moscowDate())
        val source = TinvestCorporateEvents(channel)
        service.dividends = GetDividendsResponse.newBuilder()
            .addDividends(Dividend.newBuilder().setRecordDate(Timestamp.newBuilder().setSeconds(253402300800L)))
            .build()

        val badTimestamp = shouldThrow<CorporateSourceException> {
            source.dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(1))
        }
        badTimestamp.failure shouldBe CorporateFailure.INVALID
        badTimestamp.cause shouldBe null

        service.dividends = GetDividendsResponse.newBuilder()
            .addDividends(
                Dividend.newBuilder().setRecordDate(at.toTimestamp())
                    .setDividendNet(MoneyValue.newBuilder().setCurrency("RUB").setNano(1_000_000_000)),
            )
            .build()
        val badMoney = shouldThrow<CorporateSourceException> {
            source.dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(1))
        }
        badMoney.failure shouldBe CorporateFailure.INVALID
        badMoney.cause shouldBe null
    }

    @Test
    fun `reports preserve distinct dates for a period and reject conflicting instrument`(): Unit = withService { service, channel ->
        val first = Instant.parse("2026-08-10T08:00:00Z")
        val second = Instant.parse("2026-08-10T12:00:00Z")
        service.reports = GetAssetReportsResponse.newBuilder()
            .addEvents(report("share-a", first))
            .addEvents(report("share-a", second))
            .build()
        val window = EventWindow(LocalDate.parse("2026-08-10"), LocalDate.parse("2026-08-10"))

        val rows = TinvestCorporateEvents(channel).reports(InstrumentUid("share-a"), window, Duration.ofSeconds(1))

        rows.map { it.at } shouldBe listOf(first, second)
        service.reportRequest?.instrumentId shouldBe "share-a"
        service.reportRequest?.from?.toInstant() shouldBe Instant.parse("2026-08-09T00:00:00Z")
        service.reportRequest?.to?.toInstant() shouldBe Instant.parse("2026-08-11T00:00:00Z")

        service.reports = GetAssetReportsResponse.newBuilder().addEvents(report("other-share", first)).build()
        val error = shouldThrow<CorporateSourceException> {
            TinvestCorporateEvents(channel).reports(InstrumentUid("share-a"), window, Duration.ofSeconds(1))
        }
        error.failure shouldBe CorporateFailure.INVALID
        error.cause shouldBe null
        service.reportCalls shouldBe 2
    }

    @Test
    fun `missing report date rejects its entire response`(): Unit = withService { service, channel ->
        val at = Instant.parse("2026-08-10T00:00:00Z")
        val valid = report("share-a", at)
        service.reports = GetAssetReportsResponse.newBuilder()
            .addEvents(valid).addEvents(valid.toBuilder().clearReportDate()).build()
        val window = EventWindow(at.moscowDate(), at.moscowDate())

        val error = shouldThrow<CorporateSourceException> {
            TinvestCorporateEvents(channel).reports(InstrumentUid("share-a"), window, Duration.ofSeconds(1))
        }

        error.failure shouldBe CorporateFailure.INVALID
        error.cause shouldBe null
    }

    @Test
    fun `invalid dividend created date or currency rejects the response`(): Unit = withService { service, channel ->
        val at = Instant.parse("2026-08-10T00:00:00Z")
        val valid = Dividend.newBuilder().setRecordDate(at.toTimestamp()).build()
        val invalid = listOf(
            valid.toBuilder().setCreatedAt(Timestamp.newBuilder().setNanos(-1)).build(),
            valid.toBuilder().setDividendNet(MoneyValue.newBuilder().setUnits(10).setCurrency("R1!")).build(),
        )
        val window = EventWindow(at.moscowDate(), at.moscowDate())

        for (row in invalid) {
            service.dividends = GetDividendsResponse.newBuilder().addDividends(valid).addDividends(row).build()
            val error = shouldThrow<CorporateSourceException> {
                TinvestCorporateEvents(channel).dividends(InstrumentUid("share-a"), window, Duration.ofSeconds(1))
            }
            error.failure shouldBe CorporateFailure.INVALID
            error.cause shouldBe null
        }
    }

    private class CorporateEventsService : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
        var dividends = GetDividendsResponse.getDefaultInstance()
        var reports = GetAssetReportsResponse.getDefaultInstance()
        var failure: io.grpc.Status? = null
        var dividendRequest: GetDividendsRequest? = null
        var reportRequest: GetAssetReportsRequest? = null
        var dividendCalls = 0
        var reportCalls = 0

        override fun getDividends(request: GetDividendsRequest, responseObserver: StreamObserver<GetDividendsResponse>) {
            dividendCalls++
            dividendRequest = request
            respond(responseObserver, dividends)
        }

        override fun getAssetReports(request: GetAssetReportsRequest, responseObserver: StreamObserver<GetAssetReportsResponse>) {
            reportCalls++
            reportRequest = request
            respond(responseObserver, reports)
        }

        private fun <T> respond(observer: StreamObserver<T>, response: T) {
            val failed = failure
            if (failed != null) observer.onError(failed.asRuntimeException())
            else {
                observer.onNext(response)
                observer.onCompleted()
            }
        }
    }

    private fun <T> withService(block: (CorporateEventsService, ManagedChannel) -> T): T {
        val service = CorporateEventsService()
        val name = InProcessServerBuilder.generateName()
        val server: Server = InProcessServerBuilder.forName(name).directExecutor().addService(service).build().start()
        val channel = InProcessChannelBuilder.forName(name).directExecutor().build()
        return try {
            block(service, channel)
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    private fun report(uid: String, at: Instant) = GetAssetReportsResponse.GetAssetReportsEvent.newBuilder()
        .setInstrumentId(uid)
        .setReportDate(at.toTimestamp())
        .setPeriodYear(2026)
        .setPeriodNum(2)
        .setPeriodType(GetAssetReportsResponse.AssetReportPeriodType.PERIOD_TYPE_QUARTER)
        .build()

    private fun Instant.toTimestamp() = Timestamp.newBuilder().setSeconds(epochSecond).setNanos(nano).build()
    private fun Timestamp.toInstant() = Instant.ofEpochSecond(seconds, nanos.toLong())
}
