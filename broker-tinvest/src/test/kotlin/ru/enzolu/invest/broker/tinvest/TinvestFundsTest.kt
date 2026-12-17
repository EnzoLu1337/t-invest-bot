package ru.enzolu.invest.broker.tinvest

import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.tinkoff.piapi.contract.v1.Etf
import ru.tinkoff.piapi.contract.v1.EtfsResponse
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.Quotation

class TinvestFundsTest {
    @Test fun `only unique buyable RUB funds on TQBR and no zero fee assumption`() {
        val fake = object : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
            override fun etfs(request: InstrumentsRequest, observer: StreamObserver<EtfsResponse>) {
                request.instrumentStatus shouldBe InstrumentStatus.INSTRUMENT_STATUS_BASE
                val response = EtfsResponse.newBuilder()
                fun add(id: String, edit: Etf.Builder.() -> Unit = {}) {
                    response.addInstruments(Etf.newBuilder().setUid(id).setTicker(id).setName("Fund $id")
                        .setClassCode("TQBR").setCurrency("rub").setIsin("RU000A101NZ2")
                        .setLot(1).setBuyAvailableFlag(true).apply(edit))
                }
                add("AAA") { setForIisFlag(true); setFixedCommission(Quotation.newBuilder().setNano(250000000)) }
                add("BBB") { setIsin("RU000A1002S8"); setForQualInvestorFlag(true) }
                add("CCC") { setClassCode("SPBRU") }
                add("DDD") { setBuyAvailableFlag(false) }
                add("EEE") { setCurrency("usd") }
                add("FFF") { setBlockedTcaFlag(true) }
                add("GGG") { setOtcFlag(true) }
                add("HHH") { setIsin("bad") }
                repeat(2) { add("III") }
                observer.onNext(response.build())
                observer.onCompleted()
            }
        }
        InProcessTinvest(fake).use {
            val rows = TinvestFunds(it.channel).funds()
            rows.map { it.ticker } shouldBe listOf("AAA", "BBB")
            rows.first().forIis shouldBe true
            rows.first().fee?.compareTo("0.25".toBigDecimal()) shouldBe 0
            rows.last().fee shouldBe null
            rows.last().qualifiedOnly shouldBe true
        }
    }
}
