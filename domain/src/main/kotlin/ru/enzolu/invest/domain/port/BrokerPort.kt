package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import java.time.Instant
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

/**
 * Read-only broker access. Stage 1 has no trading methods by design (spec §23); do not add any.
 * Implementations throw [BrokerException] when the broker stays unavailable after retries.
 */
interface BrokerPort {
    /** Open accounts the token can read. */
    fun accounts(): List<BrokerAccount>

    /** Current portfolio of a persisted account valued in RUB; the trading date is the Moscow date of the request. */
    fun portfolio(account: Account): PortfolioSnapshot

    /** All operations of a persisted account with time in [from, to), any state, oldest first. */
    fun operations(account: Account, from: Instant, to: Instant): List<Operation>

    /** Instrument details; null when the broker does not know the uid or its type is not modelled (futures, options). */
    fun instrument(uid: InstrumentUid): Instrument?

    fun findInstrument(ticker: String): Instrument?
    /** Exact, unambiguous supported listing only. Fail closed for adapters without lookup support. */
    fun watchInstrument(ticker: String, board: String?): Instrument? = null
    fun lastPrice(uid: InstrumentUid): LastPrice?
}

data class BrokerAccount(
    val brokerAccountId: String,
    val name: String,
    val openedAt: Instant?,
    val type: BrokerAccountType = BrokerAccountType.OTHER,
)

class BrokerException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class LastPrice(val uid: InstrumentUid, val price: BigDecimal, val time: Instant)
