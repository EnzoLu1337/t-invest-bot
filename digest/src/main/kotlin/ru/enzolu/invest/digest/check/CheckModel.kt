package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.policy.ProFormaResult
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.Limits
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account

data class CheckSuggestion(
    val uid: InstrumentUid, val ticker: String, val type: InstrumentType, val lot: Int, val currency: CurrencyCode,
)

data class CheckRequest(
    val side: TradeSide, val ticker: String, val lots: Int, val price: BigDecimal?,
    val expected: CheckSuggestion? = null,
)

data class CheckContext(val profile: InstrumentProfile, val limits: Limits)

sealed interface CheckResult {
    data class Done(
        val account: Account, val instrument: Instrument, val priceUsed: BigDecimal, val priceTime: Instant?,
        val result: ProFormaResult, val policyStatus: PolicyStatus, val before: PortfolioState,
        val context: CheckContext? = null,
    ) : CheckResult
    data class Rejected(val reason: String) : CheckResult
}
