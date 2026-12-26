package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import java.time.Clock
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BondCatalogue
import ru.enzolu.invest.domain.port.BondListing
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc

class TinvestBonds(channel: Channel, private val clock: Clock) : BondCatalogue {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun listings(): List<BondListing> {
        val request = InstrumentsRequest.newBuilder().setInstrumentStatus(InstrumentStatus.INSTRUMENT_STATUS_BASE).build()
        val rows = instruments.withDeadlineAfter(25, TimeUnit.SECONDS).bonds(request).instrumentsList
        val now = clock.instant()
        return rows.groupBy { it.uid }.values.mapNotNull { it.singleOrNull() }
            .groupBy { it.classCode to it.ticker }.values.mapNotNull { it.singleOrNull() }
            .filter { it.classCode in setOf("TQOB", "TQCB") && it.uid.isNotBlank() && validIsin(it.isin) &&
                it.ticker.isNotBlank() && it.sector.isNotBlank() && it.lot > 0 && it.buyAvailableFlag &&
                !it.blockedTcaFlag && !it.otcFlag && !it.hasCallDate() && it.currency.equals("rub", true) &&
                it.nominal.currency.equals("rub", true) && it.nominal.units > 0 }
            .map {
                BondListing(Instrument(InstrumentUid(it.uid), it.figi, it.ticker, it.classCode, it.isin,
                    InstrumentType.BOND, it.name, it.sector, it.lot, CurrencyCode.RUB, it.currentNominal(),
                    it.bondFlags(), null, now, it.forQualInvestorFlag, bondTickPoints = it.tickPoints()), it.forIisFlag)
            }
    }
}
