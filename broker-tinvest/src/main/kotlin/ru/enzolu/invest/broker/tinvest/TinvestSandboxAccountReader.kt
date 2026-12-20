package ru.enzolu.invest.broker.tinvest

import io.grpc.Channel
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.SandboxAccountReader
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.tinkoff.piapi.contract.v1.AccessLevel
import ru.tinkoff.piapi.contract.v1.AccountStatus
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.SandboxServiceGrpc
import java.util.concurrent.TimeUnit

/** Read-only sandbox account catalogue, kept separate from the write-capable order adapter. */
class TinvestSandboxAccountReader(
    channel: Channel,
    private val retry: GrpcRetry = GrpcRetry(),
) : SandboxAccountReader {
    private val sandbox = SandboxServiceGrpc.newBlockingStub(channel)

    override fun accounts(): List<BrokerAccount> = try {
        retry.call {
            sandbox.withDeadlineAfter(DEADLINE_SECONDS, TimeUnit.SECONDS)
                .getSandboxAccounts(
                    GetAccountsRequest.newBuilder()
                        .setStatus(AccountStatus.ACCOUNT_STATUS_OPEN)
                        .build(),
                )
        }.accountsList
            .filter { it.accessLevel != AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS }
            .map { BrokerAccount(it.id, it.name, null, BrokerAccountType.OTHER) }
    } catch (e: io.grpc.StatusRuntimeException) {
        throw ru.enzolu.invest.domain.port.BrokerException(
            listOfNotNull("T-Invest sandbox GetSandboxAccounts ${e.status.code}", e.status.description)
                .joinToString(": "), e,
        )
    }

    private companion object { const val DEADLINE_SECONDS = 30L }
}
