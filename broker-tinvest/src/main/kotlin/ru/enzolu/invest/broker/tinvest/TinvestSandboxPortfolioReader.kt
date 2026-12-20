package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.domain.portfolio.Account
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.SandboxServiceGrpc
import java.time.Clock
import java.util.concurrent.TimeUnit

/** Read-only sandbox portfolio adapter. It has no order or account-mutation calls. */
class TinvestSandboxPortfolioReader(
    channel: Channel,
    private val clock: Clock,
    private val retry: GrpcRetry = GrpcRetry(),
) : SandboxPortfolioReader {
    private val sandbox = SandboxServiceGrpc.newBlockingStub(channel)

    override fun portfolio(account: Account) = try {
        require(account.brokerAccountId.isNotBlank())
        retry.call {
            sandbox.withDeadlineAfter(DEADLINE_SECONDS, TimeUnit.SECONDS)
                .getSandboxPortfolio(
                    PortfolioRequest.newBuilder()
                        .setAccountId(account.brokerAccountId)
                        .setCurrency(PortfolioRequest.CurrencyRequest.RUB)
                        .build(),
                )
        }.toSnapshot(requireNotNull(account.id), clock.instant())
    } catch (e: io.grpc.StatusRuntimeException) {
        throw BrokerException(
            listOfNotNull("T-Invest sandbox GetSandboxPortfolio ${e.status.code}", e.status.description)
                .joinToString(": "), e,
        )
    }

    private companion object { const val DEADLINE_SECONDS = 30L }
}
