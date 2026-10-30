package ru.enzolu.invest.broker.tinvest

import io.grpc.Metadata
import io.grpc.stub.StreamObserver
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.GetAccountsResponse
import ru.tinkoff.piapi.contract.v1.UsersServiceGrpc

class TinvestChannelsTest {

    private val users = object : UsersServiceGrpc.UsersServiceImplBase() {
        override fun getAccounts(request: GetAccountsRequest, responseObserver: StreamObserver<GetAccountsResponse>) {
            responseObserver.onNext(GetAccountsResponse.getDefaultInstance())
            responseObserver.onCompleted()
        }
    }

    @Test
    fun `calls carry the bearer token and the app name`() {
        InProcessTinvest(users).use { server ->
            UsersServiceGrpc.newBlockingStub(server.channel).getAccounts(GetAccountsRequest.getDefaultInstance())

            val headers = server.headers.single()
            headers.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)) shouldBe "Bearer test-token"
            headers.get(Metadata.Key.of("x-app-name", Metadata.ASCII_STRING_MARSHALLER)) shouldBe "test-app"
        }
    }

    @Test
    fun `a blank token is rejected before any connection`() {
        val error = shouldThrow<IllegalArgumentException> { TinvestChannels.create("localhost:1", " ") }

        error.message shouldBe "TINVEST_TOKEN is not set"
    }
}
