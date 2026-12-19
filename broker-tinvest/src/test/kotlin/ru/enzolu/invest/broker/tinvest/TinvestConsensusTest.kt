package ru.enzolu.invest.broker.tinvest

import com.google.protobuf.Timestamp
import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.tinkoff.piapi.contract.v1.GetConsensusForecastsRequest
import ru.tinkoff.piapi.contract.v1.GetConsensusForecastsResponse
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.Page
import ru.tinkoff.piapi.contract.v1.Quotation
import ru.tinkoff.piapi.contract.v1.Recommendation

class TinvestConsensusTest {
    private val calls = mutableListOf<Page>()
    private val fake = object : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
        override fun getConsensusForecasts(request: GetConsensusForecastsRequest,
            observer: StreamObserver<GetConsensusForecastsResponse>) {
            calls += request.paging
            val item = GetConsensusForecastsResponse.ConsensusForecastsItem.newBuilder()
                .setUid("share-1").setAssetUid("asset-1")
                .setCreatedAt(Timestamp.newBuilder().setSeconds(Instant.parse("2026-12-19T10:00:00Z").epochSecond))
                .setPrognosisDate(Timestamp.newBuilder().setSeconds(Instant.parse("2027-06-30T00:00:00Z").epochSecond))
                .setBestTargetPrice(Quotation.newBuilder().setUnits(125).setNano(500_000_000))
                .setBestTargetLow(Quotation.newBuilder().setUnits(100))
                .setBestTargetHigh(Quotation.newBuilder().setUnits(150))
                .setTotalBuyRecommend(3).setTotalHoldRecommend(2).setTotalSellRecommend(1)
                .setCurrency("rub").setConsensus(Recommendation.RECOMMENDATION_BUY).build()
            observer.onNext(GetConsensusForecastsResponse.newBuilder().addItems(item).build())
            observer.onCompleted()
        }
    }

    @Test
    fun `maps bounded analyst consensus into a typed estimate`() {
        InProcessTinvest(fake).use {
            val result = TinvestConsensus(it.channel).load(setOf(InstrumentUid("share-1")))

            calls.single().limit shouldBe 100
            calls.single().pageNumber shouldBe 0
            val forecast = result.getValue(InstrumentUid("share-1"))
            forecast.createdAt shouldBe Instant.parse("2026-12-19T10:00:00Z")
            forecast.prognosisDate.toString() shouldBe "2027-06-30"
            forecast.currency shouldBe CurrencyCode.RUB
            forecast.targetPrice shouldBe BigDecimal("125.5")
            forecast.targetLow shouldBe BigDecimal("100")
            forecast.targetHigh shouldBe BigDecimal("150")
            forecast.buy shouldBe 3
            forecast.hold shouldBe 2
            forecast.sell shouldBe 1
            forecast.consensus shouldBe Recommendation.RECOMMENDATION_BUY.number
        }
    }
}
