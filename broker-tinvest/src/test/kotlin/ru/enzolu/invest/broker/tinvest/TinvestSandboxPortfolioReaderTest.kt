package ru.enzolu.invest.broker.tinvest

import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.tinkoff.piapi.contract.v1.PortfolioPosition
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.PortfolioResponse
import ru.tinkoff.piapi.contract.v1.SandboxServiceGrpc
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class TinvestSandboxPortfolioReaderTest {
    private val service = FakePortfolioService()
    private val server = InProcessTinvest(service)
    private val reader = TinvestSandboxPortfolioReader(
        server.channel,
        Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC),
        GrpcRetry(sleeper = {}),
    )

    @AfterEach fun close() = server.close()

    @Test
    fun `sandbox portfolio reader maps current portfolio without account identifiers`() {
        service.response = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(money("1234.5"))
            .setTotalAmountCurrencies(money("234.5"))
            .addPositions(PortfolioPosition.newBuilder()
                .setInstrumentUid("share-1")
                .setInstrumentType("share")
                .setQuantity(quotation("2"))
                .setCurrentPrice(money("500"))
                .build())
            .build()

        val snapshot = reader.portfolio(Account(7, "sandbox-account", AccountKind.SANDBOX_SHADOW, "Shadow", true))

        snapshot.totalValue.amount.toPlainString() shouldBe "1234.500000000"
        snapshot.cash.amount.toPlainString() shouldBe "234.500000000"
        snapshot.positions.single().instrumentUid shouldBe InstrumentUid("share-1")
        service.request.accountId shouldBe "sandbox-account"
    }
}

private class FakePortfolioService : SandboxServiceGrpc.SandboxServiceImplBase() {
    lateinit var request: PortfolioRequest
    var response: PortfolioResponse = PortfolioResponse.getDefaultInstance()

    override fun getSandboxPortfolio(request: PortfolioRequest, responseObserver: StreamObserver<PortfolioResponse>) {
        this.request = request
        responseObserver.onNext(response)
        responseObserver.onCompleted()
    }
}

private fun money(value: String) = moneyValue(value)
