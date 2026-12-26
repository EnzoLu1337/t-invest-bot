package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.policy.ProFormaResult
import ru.enzolu.invest.analytics.policy.TradeInspection
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.Limits
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account

data class CheckSuggestion(
    val uid: InstrumentUid, val ticker: String, val type: InstrumentType, val lot: Int, val currency: CurrencyCode,
    val bondBoard: String? = null, val bondNominal: Money? = null,
) {
    companion object {
        fun from(instrument: Instrument) = with(instrument) {
            val bond = type == InstrumentType.BOND
            CheckSuggestion(uid, ticker.uppercase(), type, lot, currency,
                classCode.takeIf { bond }, nominal.takeIf { bond })
        }
    }
}

data class CheckRequest(
    val side: TradeSide, val ticker: String, val lots: Int, val price: BigDecimal?,
    val expected: CheckSuggestion? = null, val expectedAccount: String? = null,
    val expectedAccounts: Set<Long>? = null,
)

data class BondCost(val cleanRub: BigDecimal, val accruedRub: BigDecimal)

data class CheckContext(
    val profile: InstrumentProfile, val limits: Limits, val inspection: TradeInspection,
    val tickers: Map<InstrumentUid, String>, val bondCost: BondCost?,
)

sealed interface CheckResult {
    data class Done(
        val account: Account, val instrument: Instrument, val priceUsed: BigDecimal, val priceTime: Instant?,
        val result: ProFormaResult, val policyStatus: PolicyStatus, val before: PortfolioState,
        val context: CheckContext? = null,
    ) : CheckResult {
        fun maximum(): Done? {
            val source = context ?: return null
            val inspection = source.inspection
            if (inspection.maximum.outcomes.single().lots == 0) return null
            val preview = inspection.copy(result = inspection.maximum, requested = inspection.atMaximum,
                allowed = inspection.atMaximum, requestedCost = inspection.maximum.outcomes.single().amountRub)
            return copy(result = preview.result, context = source.copy(inspection = preview))
        }
    }
    data class Rejected(val reason: String) : CheckResult
}
