package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import io.grpc.StatusRuntimeException
import java.math.BigDecimal
import java.math.RoundingMode
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.SandboxTradingPort
import ru.tinkoff.piapi.contract.v1.OrderDirection
import ru.tinkoff.piapi.contract.v1.OrderType
import ru.tinkoff.piapi.contract.v1.PostOrderRequest
import ru.tinkoff.piapi.contract.v1.PriceType
import ru.tinkoff.piapi.contract.v1.SandboxServiceGrpc
import ru.tinkoff.piapi.contract.v1.Quotation
import ru.tinkoff.piapi.contract.v1.TimeInForceType
import ru.tinkoff.piapi.contract.v1.GetOrderStateRequest
import java.time.Instant

/** T-Invest write adapter. Wiring stays disabled until an owner-approved sandbox smoke test. */
class TinvestSandboxTrading(
    channel: Channel,
    private val retry: GrpcRetry = GrpcRetry(),
) : SandboxTradingPort {
    private val orders = SandboxServiceGrpc.newBlockingStub(channel)

    override fun submit(request: SandboxOrderRequest): SandboxOrderReceipt {
        val response = call("PostOrder") {
            orders.withDeadlineAfter(DEADLINE_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                .postSandboxOrder(
                    PostOrderRequest.newBuilder()
                        .setInstrumentId(request.instrumentUid.value)
                        .setAccountId(request.account.brokerAccountId)
                        .setQuantity(request.quantityLots)
                        .setPrice(request.limitPrice.toQuotation())
                        .setPriceType(request.priceType.toProto())
                        .setDirection(request.side.toProto())
                        .setOrderType(OrderType.ORDER_TYPE_LIMIT)
                        .setTimeInForce(TimeInForceType.TIME_IN_FORCE_DAY)
                        .setOrderId(request.idempotencyKey)
                        .build(),
                )
        }
        return SandboxOrderReceipt(
            orderId = response.orderId,
            requestedLots = response.lotsRequested,
            executedLots = response.lotsExecuted,
            status = response.executionReportStatus.name,
            executedPrice = response.executedOrderPrice.takeIf { response.hasExecutedOrderPrice() }
                ?.toDecimal()?.takeIf { it.signum() > 0 },
            receivedAt = Instant.now(),
            executedCurrency = response.executedOrderPrice.currency.takeIf { it.isNotBlank() },
        )
    }

    override fun state(account: ru.enzolu.invest.domain.portfolio.Account, orderId: String): SandboxOrderReceipt {
        require(account.kind == ru.enzolu.invest.domain.portfolio.AccountKind.SANDBOX_SHADOW)
        require(account.active && account.id != null && account.brokerAccountId.isNotBlank())
        require(orderId.isNotBlank())
        val response = call("GetOrderState") {
            orders.withDeadlineAfter(DEADLINE_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
                .getSandboxOrderState(
                    GetOrderStateRequest.newBuilder()
                        .setAccountId(account.brokerAccountId)
                        .setOrderId(orderId)
                        .build(),
                )
        }
        return SandboxOrderReceipt(
            orderId = response.orderId,
            requestedLots = response.lotsRequested,
            executedLots = response.lotsExecuted,
            status = response.executionReportStatus.name,
            executedPrice = response.executedOrderPrice.takeIf { response.hasExecutedOrderPrice() }
                ?.toDecimal()?.takeIf { it.signum() > 0 },
            receivedAt = Instant.now(),
            executedCurrency = response.executedOrderPrice.currency.takeIf { it.isNotBlank() },
        )
    }

    private fun <T> call(rpc: String, block: () -> T): T = try {
        retry.call(block)
    } catch (e: StatusRuntimeException) {
        throw BrokerException(listOfNotNull("T-Invest sandbox $rpc ${e.status.code}", e.status.description)
            .joinToString(": "), e)
    }

    private fun BigDecimal.toQuotation(): Quotation {
        val normalized = setScale(SCALE, RoundingMode.UNNECESSARY)
        val units = normalized.toBigInteger().longValueExact()
        val nanos = normalized.subtract(BigDecimal.valueOf(units)).movePointRight(SCALE).intValueExact()
        return Quotation.newBuilder().setUnits(units).setNano(nanos).build()
    }

    private fun SandboxPriceType.toProto() = when (this) {
        SandboxPriceType.CURRENCY -> PriceType.PRICE_TYPE_CURRENCY
        SandboxPriceType.POINT -> PriceType.PRICE_TYPE_POINT
    }

    private fun ru.enzolu.invest.domain.policy.TradeSide.toProto() = when (this) {
        ru.enzolu.invest.domain.policy.TradeSide.BUY -> OrderDirection.ORDER_DIRECTION_BUY
        ru.enzolu.invest.domain.policy.TradeSide.SELL -> OrderDirection.ORDER_DIRECTION_SELL
    }

    private companion object { const val SCALE = 9; const val DEADLINE_SECONDS = 30L }
}
