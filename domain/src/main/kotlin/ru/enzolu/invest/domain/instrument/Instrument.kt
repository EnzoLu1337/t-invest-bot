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

enum class ShareType { COMMON, PREFERRED, ADR, GDR, MLP, NY_REG_SHRS, CLOSED_END_FUND, REIT }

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
    /** Explicit class from the instrument catalogue; null when unknown or not a share. */
    val shareType: ShareType? = null,
    /** Broker minimum increment in percent of nominal, only with an explicit current nominal. */
    val bondTickPoints: java.math.BigDecimal? = null,
) {
    init {
        require(lot > 0) { "Lot must be positive: $lot" }
        require(type != InstrumentType.BOND || nominal != null) { "Bond $ticker has no nominal" }
    }
}
