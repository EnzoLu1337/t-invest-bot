package ru.enzolu.invest.broker.tinvest

import ru.tinkoff.piapi.contract.v1.Etf
import ru.tinkoff.piapi.contract.v1.EtfResponse
import ru.tinkoff.piapi.contract.v1.FindInstrumentRequest
import ru.tinkoff.piapi.contract.v1.FindInstrumentResponse
import ru.tinkoff.piapi.contract.v1.InstrumentShort
import ru.tinkoff.piapi.contract.v1.GetLastPricesRequest
import ru.tinkoff.piapi.contract.v1.GetLastPricesResponse
import ru.tinkoff.piapi.contract.v1.LastPrice
import ru.tinkoff.piapi.contract.v1.MarketDataServiceGrpc
import io.grpc.Status
import io.grpc.stub.StreamObserver
import ru.tinkoff.piapi.contract.v1.Account as ProtoAccount
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.BondResponse
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.GetAccountsResponse
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorRequest
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorResponse
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentRequest
import ru.tinkoff.piapi.contract.v1.InstrumentResponse
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.OperationsServiceGrpc
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.PortfolioResponse
import ru.tinkoff.piapi.contract.v1.Share
import ru.tinkoff.piapi.contract.v1.ShareResponse
import ru.tinkoff.piapi.contract.v1.UsersServiceGrpc

private fun <T> StreamObserver<T>.reply(value: T) { onNext(value); onCompleted() }

class FakeUsers : UsersServiceGrpc.UsersServiceImplBase() {
    val requests = mutableListOf<GetAccountsRequest>()
    var accounts: List<ProtoAccount> = emptyList()
    override fun getAccounts(request: GetAccountsRequest, responseObserver: StreamObserver<GetAccountsResponse>) {
        requests += request
        responseObserver.reply(GetAccountsResponse.newBuilder().addAllAccounts(accounts).build())
    }
}

class FakeOperations : OperationsServiceGrpc.OperationsServiceImplBase() {
    val portfolioRequests = mutableListOf<PortfolioRequest>()
    var portfolio: PortfolioResponse = PortfolioResponse.getDefaultInstance()
    /** Statuses returned by the next portfolio calls before the real answer. */
    val portfolioFailures = ArrayDeque<Status>()
    val operationRequests = mutableListOf<GetOperationsByCursorRequest>()
    /** Pages keyed by the request cursor; the first page has the key "". */
    var pages: Map<String, GetOperationsByCursorResponse> = emptyMap()
    override fun getPortfolio(
        request: PortfolioRequest,
        responseObserver: StreamObserver<PortfolioResponse>,
    ) {
        portfolioRequests += request
        val failure = portfolioFailures.removeFirstOrNull()
        if (failure != null) {
            responseObserver.onError(failure.asRuntimeException())
        } else {
            responseObserver.reply(portfolio)
        }
    }
    override fun getOperationsByCursor(
        request: GetOperationsByCursorRequest,
        responseObserver: StreamObserver<GetOperationsByCursorResponse>,
    ) {
        operationRequests += request
        responseObserver.reply(pages.getValue(request.cursor))
    }
}

class FakeInstruments : InstrumentsServiceGrpc.InstrumentsServiceImplBase() {
    var instruments: Map<String, ProtoInstrument> = emptyMap()
    var shares: Map<String, Share> = emptyMap()
    var bonds: Map<String, Bond> = emptyMap()
    var etfs: Map<String, Etf> = emptyMap()
    var searchResults: List<InstrumentShort> = emptyList()
    val findRequests = mutableListOf<FindInstrumentRequest>()

    override fun etfBy(request: InstrumentRequest, responseObserver: StreamObserver<EtfResponse>) =
        responseObserver.reply(EtfResponse.newBuilder().setInstrument(etfs.getValue(request.id)).build())

    override fun findInstrument(request: FindInstrumentRequest, responseObserver: StreamObserver<FindInstrumentResponse>) {
        findRequests += request
        responseObserver.reply(FindInstrumentResponse.newBuilder().addAllInstruments(searchResults).build())
    }

    override fun getInstrumentBy(
        request: InstrumentRequest,
        responseObserver: StreamObserver<InstrumentResponse>,
    ) {
        val value = instruments[request.id]
            ?: return responseObserver.onError(Status.NOT_FOUND.withDescription("50002").asRuntimeException())
        responseObserver.reply(InstrumentResponse.newBuilder().setInstrument(value).build())
    }
    override fun shareBy(request: InstrumentRequest, responseObserver: StreamObserver<ShareResponse>) =
        responseObserver.reply(ShareResponse.newBuilder().setInstrument(shares.getValue(request.id)).build())
    override fun bondBy(request: InstrumentRequest, responseObserver: StreamObserver<BondResponse>) =
        responseObserver.reply(BondResponse.newBuilder().setInstrument(bonds.getValue(request.id)).build())

}

class FakeMarketData : MarketDataServiceGrpc.MarketDataServiceImplBase() {
    val requests = mutableListOf<GetLastPricesRequest>()
    var prices: List<LastPrice> = emptyList()

    override fun getLastPrices(request: GetLastPricesRequest, responseObserver: StreamObserver<GetLastPricesResponse>) {
        requests += request
        responseObserver.reply(GetLastPricesResponse.newBuilder().addAllLastPrices(prices).build())
    }
}
