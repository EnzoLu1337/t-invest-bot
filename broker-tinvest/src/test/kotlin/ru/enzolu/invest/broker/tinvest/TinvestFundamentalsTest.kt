package ru.enzolu.invest.broker.tinvest

import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.Ttm
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsRequest
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsResponse
import ru.tinkoff.piapi.contract.v1.GetAssetFundamentalsResponse.StatisticResponse
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.Share
import ru.tinkoff.piapi.contract.v1.ShareType
import ru.tinkoff.piapi.contract.v1.SharesResponse

class TinvestFundamentalsTest {
    private val batches = mutableListOf<List<String>>()
    private fun share(id: String, asset: String) = Share.newBuilder().setUid(id).setClassCode("TQBR")
        .setTicker("SEC$id").setIsin("RU0009029540").setSector("financial").setBuyAvailableFlag(true)
        .setForQualInvestorFlag(id == "i6").setCurrency("rub").setShareType(ShareType.SHARE_TYPE_COMMON).setAssetUid(asset).build()

    private val fake = object : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
        override fun shares(request: InstrumentsRequest, observer: StreamObserver<SharesResponse>) {
            request.instrumentStatus shouldBe InstrumentStatus.INSTRUMENT_STATUS_BASE
            observer.onNext(SharesResponse.newBuilder()
                .addAllInstruments((1..101).map { share("i$it", "a$it") })
                .addInstruments(share("alias", "a1"))
                .addInstruments(share("other", "x").toBuilder().setClassCode("OTHER"))
                .addInstruments(share("adr", "x").toBuilder().setShareType(ShareType.SHARE_TYPE_ADR))
                .addInstruments(share("blank", ""))
                .addInstruments(share("ambiguous", "a1")).addInstruments(share("ambiguous", "a2"))
                .build())
            observer.onCompleted()
        }

        override fun getAssetFundamentals(request: GetAssetFundamentalsRequest,
            observer: StreamObserver<GetAssetFundamentalsResponse>) {
            batches.add(request.assetsList)
            fun row(id: String) = StatisticResponse.newBuilder().setAssetUid(id).setCurrency("rub")
                .setRevenueTtm(120.5).setEbitdaTtm(Double.NaN).setPeRatioTtm(5.5)
                .setDividendYieldDailyTtm(6.25).setNetIncomeTtm(if (id == "a1") -25.0 else 25.0).setRoe(14.5)
            val reply = GetAssetFundamentalsResponse.newBuilder().addFundamentals(row("unexpected"))
            for (id in request.assetsList.reversed()) {
                when (id) {
                    "a2" -> reply.addFundamentals(row(id)).addFundamentals(row(id))
                    "a3" -> reply.addFundamentals(row(id).clearCurrency())
                    "a4" -> reply.addFundamentals(row(id).clearRevenueTtm().clearNetIncomeTtm())
                    "a5" -> continue
                    else -> reply.addFundamentals(row(id))
                }
            }
            observer.onNext(reply.build())
            observer.onCompleted()
        }
    }

    @Test
    fun `resolve eligible listings by uid and match only unique requested asset rows`() {
        InProcessTinvest(fake).use {
            val api = TinvestFundamentals(it.channel)
            api.load(emptySet()).size shouldBe 0
            it.headers.size shouldBe 0
            val rows = api.load(listOf("alias", "i1", "i2", "i3", "i4", "i5", "other", "adr", "blank",
                "ambiguous", "missing").map(::InstrumentUid).toSet())
            batches.single().sorted() shouldBe (1..5).map { "a$it" }
            rows.keys shouldBe setOf(InstrumentUid("i1"), InstrumentUid("alias"))
            val first = rows.getValue(InstrumentUid("i1"))
            first.assetUid shouldBe "a1"
            first.amounts shouldBe mapOf(Ttm.REVENUE to Money.of("120.5", CurrencyCode.RUB),
                Ttm.PROFIT to Money.of("-25", CurrencyCode.RUB))
            first.pe shouldBe "5.5".toBigDecimal()
            first.dividendYield shouldBe "6.25".toBigDecimal()
        }
    }

    @Test fun `screen uses only exact tradable constituents and keeps broker restrictions`() {
        InProcessTinvest(fake).use {
            val result = TinvestFundamentals(it.channel).screen(setOf("SECi7", "SECi6", "SECother", "SECadr", "unknown"))
            result.map { row -> row.ticker }.sorted() shouldBe listOf("SECi6", "SECi7")
            result.single { row -> row.ticker == "SECi6" }.qualifiedOnly shouldBe true
            batches.single().sorted() shouldBe listOf("a6", "a7")
        }
    }

    @Test
    fun `never exceed the contract batch limit`() {
        InProcessTinvest(fake).use {
            TinvestFundamentals(it.channel).load((1..101).map { InstrumentUid("i$it") }.toSet())
            batches.map { batch -> batch.size } shouldBe listOf(100, 1)
        }
    }

    @Test fun `public share feed keeps losses and never filters batches by private lists`() {
        InProcessTinvest(fake).use {
            val rows = TinvestFundamentals(it.channel).publicFigures()
            batches.map { batch -> batch.size } shouldBe listOf(100, 1)
            val loss = rows.single { row -> row.uid.value == "i1" }
            loss.figures.amounts[Ttm.PROFIT] shouldBe Money.of("-25", CurrencyCode.RUB)
            loss.ticker shouldBe "SECi1"
            loss.isin shouldBe "RU0009029540"
            rows.none { row -> row.uid.value in setOf("ambiguous", "other", "i2", "i3", "adr", "blank") } shouldBe true
        }
    }
}
