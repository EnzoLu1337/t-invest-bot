package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.validIsin
import ru.enzolu.invest.domain.port.FundCatalogue
import ru.enzolu.invest.domain.port.FundListing
import ru.tinkoff.piapi.contract.v1.InstrumentStatus
import ru.tinkoff.piapi.contract.v1.InstrumentsRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc

class TinvestFunds(channel: Channel) : FundCatalogue {
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)

    override fun funds(): List<FundListing> {
        val request = InstrumentsRequest.newBuilder().setInstrumentStatus(InstrumentStatus.INSTRUMENT_STATUS_BASE).build()
        return instruments.withDeadlineAfter(20, TimeUnit.SECONDS).etfs(request).instrumentsList
            .filter { it.classCode == "TQBR" && it.currency.equals("rub", true) && it.buyAvailableFlag &&
                !it.blockedTcaFlag && !it.otcFlag && it.lot > 0 && it.uid.isNotBlank() &&
                it.ticker.matches(TICKER) && validIsin(it.isin) }
            .groupBy { it.uid }.values.mapNotNull { it.singleOrNull() }
            .groupBy { it.ticker }.values.mapNotNull { it.singleOrNull() }
            .groupBy { it.isin }.values.mapNotNull { it.singleOrNull() }
            .map {
                FundListing(InstrumentUid(it.uid), it.ticker, it.isin, it.name, it.sector.ifBlank { null },
                    it.focusType.ifBlank { null }, it.forQualInvestorFlag, it.forIisFlag,
                    it.fixedCommission.toDecimal().takeIf { value -> value.signum() > 0 })
            }
    }

    private companion object {
        val TICKER = Regex("[A-Z0-9]{1,20}")
    }
}
