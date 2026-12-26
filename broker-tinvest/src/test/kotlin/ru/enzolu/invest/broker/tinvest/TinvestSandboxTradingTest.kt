package ru.enzolu.invest.broker.tinvest

import io.grpc.stub.StreamObserver
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.tinkoff.piapi.contract.v1.OrderDirection
import ru.tinkoff.piapi.contract.v1.OrderExecutionReportStatus
import ru.tinkoff.piapi.contract.v1.PostOrderRequest
import ru.tinkoff.piapi.contract.v1.PostOrderResponse
import ru.tinkoff.piapi.contract.v1.GetOrderStateRequest
import ru.tinkoff.piapi.contract.v1.OrderState
import ru.tinkoff.piapi.contract.v1.SandboxServiceGrpc

class TinvestSandboxTradingTest {
    private val orders = FakeOrders()
    private val server = InProcessTinvest(orders)
    private val trading = TinvestSandboxTrading(server.channel, GrpcRetry(sleeper = {}))

    @AfterEach fun close() = server.close()

    @Test
    fun `sandbox adapter posts idempotent limit order and maps receipt`() {
        orders.response = PostOrderResponse.newBuilder()
            .setOrderId("order-1")
            .setExecutedOrderPrice(ru.tinkoff.piapi.contract.v1.MoneyValue.newBuilder().setCurrency("rub").setUnits(105))
            .setLotsRequested(2)
            .setLotsExecuted(1)
            .setExecutionReportStatus(OrderExecutionReportStatus.EXECUTION_REPORT_STATUS_PARTIALLYFILL)
            .build()

        val receipt = trading.submit(
            SandboxOrderRequest(Account(7, "sandbox-account", AccountKind.SANDBOX_SHADOW, "Shadow", true),
                InstrumentUid("share-1"), TradeSide.BUY, 2, BigDecimal("105.25"),
                SandboxPriceType.CURRENCY, "shadow:42:share-1:7"),
        )

        receipt.executedCurrency shouldBe "rub"
        receipt.orderId shouldBe "order-1"
        receipt.requestedLots shouldBe 2
        receipt.executedLots shouldBe 1
        orders.request.accountId shouldBe "sandbox-account"
        orders.request.instrumentId shouldBe "share-1"
        orders.request.quantity shouldBe 2
        orders.request.direction shouldBe OrderDirection.ORDER_DIRECTION_BUY
        orders.request.orderId shouldBe "shadow:42:share-1:7"
        orders.request.price.units shouldBe 105L
        orders.request.price.nano shouldBe 250_000_000
    }

    @Test
    fun `bond points use the exact tick without rounding in the wire quotation`() {
        orders.response = PostOrderResponse.newBuilder().setOrderId("bond-1").setLotsRequested(2)
            .setExecutionReportStatus(OrderExecutionReportStatus.EXECUTION_REPORT_STATUS_NEW).build()
        val request = SandboxOrderRequest(Account(7, "sandbox-account", AccountKind.SANDBOX_SHADOW, "Shadow", true),
            InstrumentUid("bond-1"), TradeSide.BUY, 2, BigDecimal("100.025"),
            SandboxPriceType.POINT, "shadow:42:bond-1:7", tickPoints = BigDecimal("0.005"))
        trading.submit(request)
        orders.request.priceType shouldBe ru.tinkoff.piapi.contract.v1.PriceType.PRICE_TYPE_POINT
        orders.request.price.units shouldBe 100L
        orders.request.price.nano shouldBe 25_000_000
        io.kotest.assertions.throwables.shouldThrow<IllegalArgumentException> {
            trading.submit(request.copy(limitPrice = BigDecimal("100.001")))
        }
        io.kotest.assertions.throwables.shouldThrow<IllegalArgumentException> {
            trading.submit(request.copy(tickPoints = null))
        }
        orders.request.price.nano shouldBe 25_000_000
    }

    @Test
    fun `sandbox adapter reconciles order state by account and order id`() {
        orders.state = OrderState.newBuilder()
            .setOrderId("shadow-order")
            .setExecutedOrderPrice(ru.tinkoff.piapi.contract.v1.MoneyValue.newBuilder().setCurrency("pt.").setUnits(100))
            .setLotsRequested(2)
            .setLotsExecuted(1)
            .setExecutionReportStatus(OrderExecutionReportStatus.EXECUTION_REPORT_STATUS_PARTIALLYFILL)
            .build()

        val receipt = trading.state(
            Account(7, "sandbox-account", AccountKind.SANDBOX_SHADOW, "Shadow", true),
            "shadow-order",
        )

        receipt.executedCurrency shouldBe "pt."
        receipt.orderId shouldBe "shadow-order"
        receipt.requestedLots shouldBe 2
        receipt.executedLots shouldBe 1
        orders.stateRequest.accountId shouldBe "sandbox-account"
        orders.stateRequest.orderId shouldBe "shadow-order"
    }
}

private class FakeOrders : SandboxServiceGrpc.SandboxServiceImplBase() {
    lateinit var request: PostOrderRequest
    var response: PostOrderResponse = PostOrderResponse.getDefaultInstance()
    var state: OrderState = OrderState.getDefaultInstance()
    lateinit var stateRequest: GetOrderStateRequest

    override fun postSandboxOrder(request: PostOrderRequest, responseObserver: StreamObserver<PostOrderResponse>) {
        this.request = request
        responseObserver.onNext(response)
        responseObserver.onCompleted()
    }

    override fun getSandboxOrderState(request: GetOrderStateRequest, responseObserver: StreamObserver<OrderState>) {
        stateRequest = request
        responseObserver.onNext(state)
        responseObserver.onCompleted()
    }
}
