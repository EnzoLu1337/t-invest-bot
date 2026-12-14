package ru.enzolu.invest.digest.collect

import ru.enzolu.invest.domain.port.LastPrice
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.BrokerPort
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

val SBER = InstrumentUid("sber-uid")
val OP_TS: Instant = Instant.parse("2026-10-28T10:00:00Z")

fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

fun sberInstrument(updatedAt: Instant, name: String = "Сбербанк") = Instrument(
    uid = SBER, figi = "BBG004730N88", ticker = "SBER", classCode = "TQBR", isin = "RU0009029540",
    type = InstrumentType.SHARE, name = name, sector = "financial", lot = 1, currency = CurrencyCode.RUB,
    nominal = null, flags = emptySet(), emitterId = null, updatedAt = updatedAt,
)

/** One account with one SBER position worth 90 000 ₽ plus 10 000 ₽ cash, and one buy operation. */
class FakeBroker(private val now: Instant) : BrokerPort {
    var accounts = listOf(BrokerAccount("2000123456", "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")))
    var failInstruments = false
    var failOperations = false
    var operationId = "op-1"
    val operationRequests = mutableListOf<Pair<Instant, Instant>>()
    val instrumentRequests = mutableListOf<InstrumentUid>()

    var catalogue: Map<InstrumentUid, Instrument> = mapOf(SBER to sberInstrument(now))
    var foundInstrument: Instrument? = null
    var quotedPrice: LastPrice? = null

    override fun findInstrument(ticker: String): Instrument? = foundInstrument?.takeIf { it.ticker.equals(ticker, ignoreCase = true) }
    override fun lastPrice(uid: InstrumentUid): LastPrice? = quotedPrice?.takeIf { it.uid == uid }

    override fun accounts() = accounts

    override fun portfolio(account: Account) = PortfolioSnapshot(
        accountId = account.id!!, tradingDate = now.moscowDate(), takenAt = now,
        totalValue = rub("100000"), cash = rub("10000"),
        positions = listOf(Position(SBER, BigDecimal("300"), rub("90000"), rub("300"), rub("280"), null, rub("6000"))),
    )

    override fun operations(account: Account, from: Instant, to: Instant): List<Operation> {
        operationRequests += from to to
        if (failOperations) throw BrokerException("T-Invest UNAVAILABLE")
        return listOf(
            Operation(
                brokerOpId = operationId, accountId = account.id!!, parentBrokerOpId = null, ts = OP_TS,
                type = OperationType.BUY, rawType = "OPERATION_TYPE_BUY", state = OperationState.EXECUTED,
                instrumentUid = SBER, quantity = BigDecimal("300"), price = rub("280"), amount = rub("-84000"),
            ),
        ).filter { it.ts >= from && it.ts < to }
    }

    override fun instrument(uid: InstrumentUid): Instrument? {
        instrumentRequests += uid
        if (failInstruments) throw BrokerException("T-Invest UNAVAILABLE")
        return catalogue[uid]
    }
}

class InMemoryAccounts : AccountRepository {
    private val rows = mutableListOf<Account>()

    override fun upsert(account: Account): Account {
        val index = rows.indexOfFirst { it.brokerAccountId == account.brokerAccountId }
        return if (index >= 0) {
            account.copy(id = rows[index].id).also { rows[index] = it }
        } else {
            account.copy(id = rows.size + 1L).also { rows += it }
        }
    }

    override fun findByBrokerAccountId(brokerAccountId: String) = rows.firstOrNull { it.brokerAccountId == brokerAccountId }

    override fun findAllActive() = rows.filter { it.active }
}

class InMemoryInstruments : InstrumentRepository {
    private val rows = mutableMapOf<InstrumentUid, Instrument>()

    override fun upsert(instrument: Instrument) {
        rows[instrument.uid] = instrument
    }

    override fun findByUid(uid: InstrumentUid) = rows[uid]

    override fun findByUids(uids: Collection<InstrumentUid>) = uids.mapNotNull { rows[it] }
}

class InMemorySnapshots : PortfolioSnapshotRepository {
    var flags = SnapshotFlags()
    override fun snapshotFlags() = flags
    private val rows = mutableMapOf<Pair<Long, LocalDate>, PortfolioSnapshot>()

    override fun save(snapshot: PortfolioSnapshot) {
        rows[snapshot.accountId to snapshot.tradingDate] = snapshot
    }

    override fun findLatest(accountId: Long) = rows.values.filter { it.accountId == accountId }.maxByOrNull { it.tradingDate }

    override fun findRange(accountId: Long, from: LocalDate, to: LocalDate) =
        rows.values.filter { it.accountId == accountId && it.tradingDate in from..to }.sortedBy { it.tradingDate }
}

class InMemoryOperations : OperationRepository {
    private val rows = mutableListOf<Operation>()

    override fun saveAll(operations: List<Operation>) {
        operations.forEach { op ->
            rows.removeIf { it.accountId == op.accountId && it.brokerOpId == op.brokerOpId }
            rows += op
        }
    }

    override fun findSince(accountId: Long, from: Instant) =
        rows.filter { it.accountId == accountId && it.ts >= from }.sortedBy { it.ts }

    override fun latestTs(accountId: Long) = rows.filter { it.accountId == accountId }.maxOfOrNull { it.ts }

    override fun replaceSince(accountId: Long, from: Instant, operations: List<Operation>) {
        rows.removeIf { it.accountId == accountId && it.ts >= from }
        saveAll(operations)
    }
}
