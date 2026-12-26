package ru.enzolu.invest.broker.tinvest

import ru.tinkoff.piapi.contract.v1.FindInstrumentRequest
import ru.tinkoff.piapi.contract.v1.MarketDataServiceGrpc
import ru.tinkoff.piapi.contract.v1.GetLastPricesRequest
import ru.enzolu.invest.domain.port.LastPrice
import ru.tinkoff.piapi.contract.v1.AccountType
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import io.grpc.Channel
import io.grpc.Status
import io.grpc.StatusRuntimeException
import java.time.Clock
import java.time.Instant
import java.util.concurrent.TimeUnit
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.tinkoff.piapi.contract.v1.AccessLevel
import ru.tinkoff.piapi.contract.v1.AccountStatus
import ru.tinkoff.piapi.contract.v1.GetAccountsRequest
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorRequest
import ru.tinkoff.piapi.contract.v1.InstrumentIdType
import ru.tinkoff.piapi.contract.v1.InstrumentRequest
import ru.tinkoff.piapi.contract.v1.InstrumentsServiceGrpc
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationsServiceGrpc
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.UsersServiceGrpc

/** Read-only T-Invest adapter. Only query RPCs are used; the class has no order or trading calls. */
class TinvestBroker(
    channel: Channel,
    private val clock: Clock,
    private val retry: GrpcRetry = GrpcRetry(),
) : BrokerPort {
    private val users = UsersServiceGrpc.newBlockingStub(channel)
    private val ops = OperationsServiceGrpc.newBlockingStub(channel)
    private val instruments = InstrumentsServiceGrpc.newBlockingStub(channel)
    private val marketData = MarketDataServiceGrpc.newBlockingStub(channel)

    override fun accounts(): List<BrokerAccount> = call("GetAccounts") {
        users.deadline().getAccounts(
            GetAccountsRequest.newBuilder().setStatus(AccountStatus.ACCOUNT_STATUS_OPEN).build(),
        )
    }.accountsList.filter { it.accessLevel != AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS }
        .map {
            BrokerAccount(it.id, it.name, if (it.hasOpenedDate()) it.openedDate.toInstant() else null, it.type.toDomain())
        }

    override fun portfolio(account: Account): PortfolioSnapshot {
        val id = account.persistedId()
        val request = PortfolioRequest.newBuilder()
            .setAccountId(account.brokerAccountId)
            .setCurrency(PortfolioRequest.CurrencyRequest.RUB)
            .build()
        return call("GetPortfolio") { ops.deadline().getPortfolio(request) }.toSnapshot(id, clock.instant())
    }

    override fun operations(account: Account, from: Instant, to: Instant): List<Operation> {
        val id = account.persistedId()
        val items = mutableListOf<OperationItem>()
        var cursor = ""
        do {
            val request = GetOperationsByCursorRequest.newBuilder()
                .setAccountId(account.brokerAccountId)
                .setFrom(from.toTimestamp())
                .setTo(to.toTimestamp())
                .setLimit(PAGE_SIZE)
                .setWithoutTrades(true)
                .also { if (cursor.isNotEmpty()) it.cursor = cursor }
                .build()
            val page = call("GetOperationsByCursor") { ops.deadline().getOperationsByCursor(request) }
            items += page.itemsList
            check(!page.hasNext || page.nextCursor.isNotEmpty()) { "T-Invest returned has_next without next_cursor" }
            check(!page.hasNext || page.nextCursor != cursor) {
                "T-Invest repeated operations cursor: ${page.nextCursor}"
            }
            cursor = page.nextCursor
        } while (page.hasNext)
        return items.map { it.toOperation(id) }.filter { it.ts < to }.sortedBy { it.ts }
    }

    override fun instrument(uid: InstrumentUid): Instrument? {
        val request = InstrumentRequest.newBuilder()
            .setIdType(InstrumentIdType.INSTRUMENT_ID_TYPE_UID)
            .setId(uid.value)
            .build()
        val base = callOrNull("GetInstrumentBy") { instruments.deadline().getInstrumentBy(request) }?.instrument ?: return null
        val type = base.instrumentKind.toDomainType() ?: return null
        val updated = clock.instant()
        return when (type) {
            InstrumentType.SHARE -> callOrNull("ShareBy") { instruments.deadline().shareBy(request) }?.instrument
                ?.let { base.toDomainShare(it, updated) }
            InstrumentType.ETF -> callOrNull("EtfBy") { instruments.deadline().etfBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, null, emptySet(), updated,
                    qualifiedOnly = it.forQualInvestorFlag, fundFocus = it.focusType) }
            InstrumentType.BOND -> callOrNull("BondBy") { instruments.deadline().bondBy(request) }?.instrument
                ?.let { base.toDomain(type, it.sector, it.currentNominal(), it.bondFlags(), updated,
                    qualifiedOnly = it.forQualInvestorFlag).copy(bondTickPoints = it.tickPoints().takeIf { _ ->
                        it.uid == uid.value && it.classCode == base.classCode && it.ticker == base.ticker && it.lot == base.lot
                    }) }
            InstrumentType.CURRENCY -> base.toDomain(type, null, null, emptySet(), updated)
        }
    }

    private fun Account.persistedId(): Long = requireNotNull(id) { "Account $brokerAccountId is not persisted" }

    private fun <T> call(rpc: String, block: () -> T): T = try {
        retry.call(block)
    } catch (e: StatusRuntimeException) {
        throw e.toBrokerException(rpc)
    }

    private fun <T> callOrNull(rpc: String, block: () -> T): T? = try {
        retry.call(block)
    } catch (e: StatusRuntimeException) {
        if (e.status.code == Status.Code.NOT_FOUND) null else throw e.toBrokerException(rpc)
    }

    /** The RPC name tells which call failed: T-API error codes alone do not. */
    private fun StatusRuntimeException.toBrokerException(rpc: String): BrokerException =
        BrokerException(
            listOfNotNull("T-Invest $rpc ${status.code}", status.description).joinToString(": "),
            this,
        )

    private fun <S : io.grpc.stub.AbstractStub<S>> S.deadline(): S =
        withDeadlineAfter(DEADLINE_SECONDS, TimeUnit.SECONDS)

    private companion object {
        val BOARD_ORDER = listOf("TQBR", "TQTF", "TQOB", "TQCB", "TQIR")
        const val DEADLINE_SECONDS = 30L
        const val PAGE_SIZE = 1000
    }

    private fun AccountType.toDomain(): BrokerAccountType = when (this) {
        AccountType.ACCOUNT_TYPE_TINKOFF -> BrokerAccountType.BROKERAGE
        AccountType.ACCOUNT_TYPE_TINKOFF_IIS -> BrokerAccountType.IIS
        AccountType.ACCOUNT_TYPE_INVEST_BOX -> BrokerAccountType.INVEST_BOX
        AccountType.ACCOUNT_TYPE_DFA -> BrokerAccountType.DFA
        else -> BrokerAccountType.OTHER
    }

    private fun search(ticker: String) =
        call("FindInstrument") {
            instruments.deadline().findInstrument(FindInstrumentRequest.newBuilder().setQuery(ticker).build())
        }.instrumentsList.filter { it.ticker.equals(ticker, ignoreCase = true) }

    override fun watchInstrument(ticker: String, board: String?): Instrument? {
        val match = search(ticker).filter { it.classCode in BOARD_ORDER && (board == null || it.classCode == board) }
            .distinctBy { it.uid }.singleOrNull() ?: return null
        return instrument(InstrumentUid(match.uid))?.takeIf {
            it.uid.value == match.uid && it.ticker.equals(ticker, true) && it.classCode == match.classCode
        }
    }

    override fun findInstrument(ticker: String): Instrument? {
        val exact = search(ticker)
        val selected = BOARD_ORDER.firstNotNullOfOrNull { board -> exact.firstOrNull { it.classCode == board } } ?: return null
        return instrument(InstrumentUid(selected.uid))
    }

    override fun lastPrice(uid: InstrumentUid): LastPrice? = call("GetLastPrices") {
        marketData.deadline().getLastPrices(GetLastPricesRequest.newBuilder().addInstrumentId(uid.value).build())
    }.lastPricesList.firstOrNull { it.instrumentUid == uid.value }
        ?.let { LastPrice(uid, it.price.toDecimal(), it.time.toInstant()) }
}
