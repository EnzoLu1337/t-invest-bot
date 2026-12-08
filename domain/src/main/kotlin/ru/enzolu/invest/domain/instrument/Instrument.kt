package ru.enzolu.invest.domain.instrument

import java.time.Instant
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

/** T-Invest instrument_uid — the primary instrument identity; tickers are for display only. */
@JvmInline
value class InstrumentUid(val value: String) {
    init {
        require(value.isNotBlank()) { "Blank instrument uid" }
    }

    override fun toString(): String = value
}

enum class InstrumentType { SHARE, BOND, ETF, CURRENCY }

enum class BondFlag { FLOATING, AMORTIZING, PERPETUAL, SUBORDINATED }

data class Instrument(
    val uid: InstrumentUid,
    val figi: String,
    val ticker: String,
    val classCode: String,
    val isin: String?,
    val type: InstrumentType,
    val name: String,
    val sector: String?,
    val lot: Int,
    val currency: CurrencyCode,
    /** Current nominal for bonds; null for other types. */
    val nominal: Money?,
    val flags: Set<BondFlag>,
    /** MOEX ISS EMITTER_ID — groups instruments of one issuer. */
    val emitterId: String?,
    val updatedAt: Instant,
    val qualifiedOnly: Boolean = false,
    val fundFocus: String? = null,
) {
    init {
        require(lot > 0) { "Lot must be positive: $lot" }
        require(type != InstrumentType.BOND || nominal != null) { "Bond $ticker has no nominal" }
    }
}
