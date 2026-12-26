package ru.enzolu.invest.broker.tinvest

import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import java.time.Clock
import org.junit.jupiter.api.Test
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.BondsResponse
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.MoneyValue

class TinvestBondsTest {
    @Test fun `base catalogue checks both currencies and excludes blocked or ambiguous issues`() {
        val issue = Bond.newBuilder().setUid("one").setClassCode("TQOB").setLot(1).setTicker("SU26212RMFS9")
            .setIsin("RU000A0JTK38").setSector("government").setBuyAvailableFlag(true).setCurrency("rub")
            .setMinPriceIncrement(ru.tinkoff.piapi.contract.v1.Quotation.newBuilder().setNano(10_000_000))
            .setNominal(MoneyValue.newBuilder().setCurrency("rub").setUnits(1000)).setForIisFlag(true).build()
        val fake = object : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
            override fun bonds(request: InstrumentsRequest, observer: StreamObserver<BondsResponse>) {
                request.instrumentStatus shouldBe InstrumentStatus.INSTRUMENT_STATUS_BASE
                val response = BondsResponse.newBuilder().addInstruments(issue)
                fun add(id: String, edit: Bond.Builder.() -> Unit) {
                    response.addInstruments(issue.toBuilder().setTicker(id).setUid(id).apply(edit))
                }
                add("BYM000001818") { setNominal(issue.nominal.toBuilder().setCurrency("cny")) }
                add("TWO") { setBlockedTcaFlag(true) }
                add("THREE") { setBuyAvailableFlag(false) }
                add("FOUR") { setCurrency("usd") }
                repeat(2) { add("FIVE") {} }
                observer.onNext(response.build())
                observer.onCompleted()
            }
        }
        InProcessTinvest(fake).use {
            val result = TinvestBonds(it.channel, Clock.systemUTC()).listings().single()
            result.instrument.bondTickPoints?.compareTo("0.01".toBigDecimal()) shouldBe 0
            result.instrument.ticker shouldBe issue.ticker
            result.instrument.isin shouldBe issue.isin
            result.forIis shouldBe true
        }
    }
}
