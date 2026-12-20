package ru.enzolu.invest.broker.tinvest

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.util.UUID
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.SandboxOrderRequest
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.tinkoff.piapi.contract.v1.AccessLevel
import ru.tinkoff.piapi.contract.v1.AccountStatus
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.OpenSandboxAccountRequest
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.SandboxPayInRequest
import ru.tinkoff.piapi.contract.v1.SandboxServiceGrpc

/** Opt-in read-only connectivity smoke. It never submits an order or prints account data. */
class TinvestSandboxLiveSmokeTest {
    @Test
    fun `sandbox token can read open accounts`() {
        assumeTrue(System.getenv("RUN_TINVEST_SANDBOX_SMOKE") == "true")
        val token = System.getenv("TINVEST_SANDBOX_TOKEN").orEmpty()
        assumeTrue(token.isNotBlank())
        val target = System.getenv("TINVEST_SANDBOX_TARGET")
            ?.takeIf(String::isNotBlank)
            ?: TinvestChannels.SANDBOX_TARGET
        val channel = TinvestChannels.create(target, token, appName = "enzolu.invest.sandbox.smoke")
        try {
            SandboxServiceGrpc.newBlockingStub(channel).getSandboxAccounts(
                GetAccountsRequest.newBuilder()
                    .setStatus(AccountStatus.ACCOUNT_STATUS_OPEN)
                    .build(),
            )
        } finally {
            channel.shutdownNow()
        }
    }

    /** Opt-in write smoke. It submits one limit order and reconciles it. */
    @Test
    fun `sandbox token can submit and reconcile one idempotent limit order`() {
        assumeTrue(System.getenv("RUN_TINVEST_SANDBOX_ORDER_SMOKE") == "true")
        val token = System.getenv("TINVEST_SANDBOX_TOKEN").orEmpty()
        assumeTrue(token.isNotBlank())
        val target = System.getenv("TINVEST_SANDBOX_TARGET")
            ?.takeIf(String::isNotBlank)
            ?: TinvestChannels.SANDBOX_TARGET
        val channel = TinvestChannels.create(target, token, appName = "enzolu.invest.sandbox.order-smoke")
        try {
            val broker = TinvestBroker(channel, Clock.systemUTC())
            val brokerAccountId = sandboxAccountId(channel)
            val ticker = System.getenv("TINVEST_SANDBOX_SMOKE_TICKER").orEmpty().ifBlank { "SBER" }
            val instrument = sequenceOf(ticker, "SBER", "VTBR", "GAZP", "YNDX")
                .distinct()
                .mapNotNull { broker.findInstrument(it) }
                .firstOrNull { broker.lastPrice(it.uid)?.price?.signum() == 1 }
                ?: error("Sandbox smoke instrument is unavailable")
            val lastPrice = requireNotNull(broker.lastPrice(instrument.uid))
            val account = Account(
                id = 1L,
                brokerAccountId = brokerAccountId,
                kind = AccountKind.SANDBOX_SHADOW,
                name = "sandbox smoke",
                active = true,
            )
            ensureSandboxCash(channel, account.brokerAccountId, lastPrice.price.multiply(BigDecimal.valueOf(instrument.lot.toLong())))
            val request = SandboxOrderRequest(
                account = account,
                instrumentUid = instrument.uid,
                side = TradeSide.BUY,
                quantityLots = 1,
                limitPrice = lastPrice.price.setScale(9, RoundingMode.UNNECESSARY),
                priceType = SandboxPriceType.CURRENCY,
                idempotencyKey = System.getenv("TINVEST_SANDBOX_SMOKE_ORDER_KEY")
                    ?.takeIf(String::isNotBlank)
                    ?: UUID.randomUUID().toString(),
            )
            val trading = TinvestSandboxTrading(channel)
            val first = trading.submit(request)
            val replay = runCatching { trading.submit(request) }
            if (replay.isSuccess) {
                check(first.orderId == replay.getOrThrow().orderId) { "Sandbox order idempotency check failed" }
            } else {
                val failure = replay.exceptionOrNull()
                check(failure is BrokerException && failure.message?.contains("30057") == true) {
                    "Sandbox duplicate order was not rejected as idempotent"
                }
            }
            val state = trading.state(account, first.orderId)
            check(state.orderId == first.orderId) { "Sandbox order state id mismatch" }
            check(state.requestedLots == 1L) { "Sandbox order requested lots mismatch" }
            check(state.executedLots in 0..state.requestedLots) { "Sandbox order executed lots out of range" }
        } finally {
            channel.shutdownNow()
        }
    }

    private fun sandboxAccountId(channel: io.grpc.Channel): String {
        val sandbox = SandboxServiceGrpc.newBlockingStub(channel)
        val request = GetAccountsRequest.newBuilder()
            .setStatus(AccountStatus.ACCOUNT_STATUS_OPEN)
            .build()
        val existing = sandbox.getSandboxAccounts(request).accountsList
            .firstOrNull { it.accessLevel != AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS }
        if (existing != null) return existing.id

        val opened = sandbox.openSandboxAccount(
            OpenSandboxAccountRequest.newBuilder().setName("Invest bot order smoke").build(),
        ).accountId
        repeat(10) {
            val ready = sandbox.getSandboxAccounts(request).accountsList
                .firstOrNull { it.id == opened && it.accessLevel != AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS }
            if (ready != null) return ready.id
            Thread.sleep(500)
        }
        error("Sandbox account did not become ready")
    }

    private fun ensureSandboxCash(channel: io.grpc.Channel, accountId: String, required: BigDecimal) {
        val sandbox = SandboxServiceGrpc.newBlockingStub(channel)
        val portfolio = sandbox.getSandboxPortfolio(
            PortfolioRequest.newBuilder()
                .setAccountId(accountId)
                .setCurrency(PortfolioRequest.CurrencyRequest.RUB)
                .build(),
        )
        val cash = portfolio.totalAmountCurrencies
        val available = BigDecimal.valueOf(cash.units).add(BigDecimal.valueOf(cash.nano.toLong()).movePointLeft(9))
        if (available < required) {
            sandbox.sandboxPayIn(
                SandboxPayInRequest.newBuilder()
                    .setAccountId(accountId)
                    .setAmount(MoneyValue.newBuilder().setCurrency("RUB").setUnits(1_000_000L).build())
                    .build(),
            )
        }
    }
}
