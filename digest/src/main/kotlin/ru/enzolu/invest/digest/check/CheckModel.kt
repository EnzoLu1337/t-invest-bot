package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.time.Instant
import ru.enzolu.invest.analytics.policy.PortfolioState
import ru.enzolu.invest.analytics.policy.ProFormaResult
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account

data class CheckRequest(val side: TradeSide, val ticker: String, val lots: Int, val price: BigDecimal?)

sealed interface CheckResult {
    data class Done(
        val account: Account, val instrument: Instrument, val priceUsed: BigDecimal, val priceTime: Instant?,
        val result: ProFormaResult, val policyStatus: PolicyStatus, val before: PortfolioState,
    ) : CheckResult
    data class Rejected(val reason: String) : CheckResult
}
