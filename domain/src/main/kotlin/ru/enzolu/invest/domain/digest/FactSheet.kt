package ru.enzolu.invest.domain.digest

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.price.PriceBasis
import ru.enzolu.invest.domain.portfolio.BrokerAccountType

/** Origin of a persisted or calculated observation. */
enum class FactSource { TINVEST, MOEX_ISS, CBR, POLICY, CALC }

enum class FactMetric {
    TOTAL, CASH, QUANTITY, MARKET_VALUE, ACCRUED, PE_RATIO, DIVIDEND_YIELD,
    CONSENSUS_TARGET_PRICE, CONSENSUS_TARGET_LOW, CONSENSUS_TARGET_HIGH,
    CONSENSUS_BUY_COUNT, CONSENSUS_HOLD_COUNT, CONSENSUS_SELL_COUNT, CONSENSUS_RECOMMENDATION,
    INDEX_CLOSE, KEY_RATE, FX, CURVE_YIELD, BOND_YIELD, EFFECTIVE_DATE,
    COMPARISON_FROM, VALUE_CHANGE, NET_EXTERNAL_FLOW, FLOW_ADJUSTED_CHANGE, PRICE_CONTRIBUTION,
    CLOSE_FROM, CLOSE_TO, CLOSE_CHANGE, CASH_SHARE, OUTSIDE_BAND, LIMIT_EXCESS, TWR_FROM, TWR, CURRENT_DRAWDOWN, MAX_DRAWDOWN,
    MCFTR_RETURN, POLICY_RETURN, RATE_UP_1PP, EVENT_DATE, EVENT_AMOUNT,
    LOCAL_PERIOD_PROFIT, LOCAL_DEPOSITS, LOCAL_WITHDRAWALS, LOCAL_INTERVAL_RETURN,
    INPUT_TOTAL, INPUT_TRANSFER, INPUT_QUANTITY, INPUT_PRICE, INPUT_CLOSE, INPUT_RATE, INPUT_TARGET, INPUT_LIMIT,
    INPUT_BAND, INPUT_CLASS_VALUE, INPUT_POLICY_TOTAL, INPUT_PAYMENT, INPUT_ACCRUED, INPUT_DURATION,
    INPUT_DIRTY, INPUT_IMPACT, INPUT_FX, INPUT_VALUE, INPUT_SETTLEMENT, INPUT_OFFER, INPUT_REPAYMENT, INPUT_COUPON;

    val localOnly: Boolean get() = name.startsWith("INPUT_") || name.startsWith("LOCAL_")
}

enum class FactUnit { MONEY, PIECES, POINTS, PERCENT, PERCENT_POINTS, RATIO, RUB_PER_UNIT, YEARS, DATE }

sealed interface FactValue {
    data class Decimal(val amount: BigDecimal, val unit: FactUnit, val currency: CurrencyCode? = null) : FactValue {
        init {
            require(unit != FactUnit.DATE) { "Decimal fact cannot use DATE unit" }
            require((unit in CURRENCY_UNITS) == (currency != null)) {
                "Currency is required exactly for MONEY and RUB_PER_UNIT facts"
            }
        }

        private companion object {
            val CURRENCY_UNITS = setOf(FactUnit.MONEY, FactUnit.RUB_PER_UNIT)
        }
    }

    data class Day(val date: LocalDate) : FactValue
}

data class Fact(
    val id: String,
    val metric: FactMetric,
    val value: FactValue,
    val source: FactSource,
    val date: LocalDate,
    val observedAt: Instant? = null,
    val fetchedAt: Instant? = null,
    val priceBasis: PriceBasis? = null,
    val accountRef: String? = null,
    val instrumentRef: String? = null,
    val dimension: String? = null,
    val formula: String? = null,
    val inputs: List<String> = emptyList(),
) {
    init {
        require(inputs.none(String::isBlank)) { "Fact input IDs must not be blank" }
        if (source == FactSource.CALC) {
            require(!formula.isNullOrBlank()) { "Calculated facts require a formula" }
            require(inputs.isNotEmpty()) { "Calculated facts require input fact IDs" }
        }
        if (metric == FactMetric.EFFECTIVE_DATE) require(value is FactValue.Day) {
            "Effective-date facts require a day value"
        }
    }
}

enum class InputIssue {
    MISSING_PORTFOLIO, STALE_PORTFOLIO, FUTURE_PORTFOLIO, MISSING_TOTAL, MISSING_CASH,
    UNRESOLVED_HOLDING, MISSING_HOLDING_PRICE,
    CONSISTENCY, PARTIAL_POLICY, NO_CURRENT_HOLDINGS, NO_MARKET_OBSERVATION,
    FUTURE_MARKET_OBSERVATION, MISSING_POLICY, INVALID_POLICY, INVALID_OVERRIDES,
}

data class DigestInstrument(val ref: String, val code: String, val label: String)

/** Position values are display-only: the sheet does not carry the per-unit inputs for these products. */
data class DigestHolding(
    val instrumentRef: String?,
    val label: String,
    val factIds: List<String>,
    val displayValue: Money? = null,
    val displayAccrued: Money? = null,
)

data class DigestAccount(
    val ref: String,
    val type: BrokerAccountType,
    val snapshotDate: LocalDate?,
    val takenAt: Instant?,
    val factIds: List<String>,
    val holdings: List<DigestHolding>,
    val issues: Set<InputIssue>,
)

data class MarketGap(val metric: FactMetric, val dimension: String?, val issue: InputIssue)

data class FactSheet(
    val date: LocalDate,
    val capturedAt: Instant,
    val accounts: List<DigestAccount>,
    val instruments: List<DigestInstrument>,
    val facts: List<Fact>,
    val issues: Set<InputIssue>,
    val marketGaps: List<MarketGap>,
    val policyStatus: PolicyStatus?,
    val commentaryAllowed: Boolean,
    val corporate: List<CorporateEvidence>? = null,
) {
    init {
        require(accounts.map { it.ref }.distinct().size == accounts.size) { "Duplicate account ref" }
        require(instruments.map { it.ref }.distinct().size == instruments.size) { "Duplicate instrument ref" }
        require(facts.map { it.id }.distinct().size == facts.size) { "Duplicate fact ID" }
        val accountRefs = accounts.map { it.ref }.toSet()
        val instrumentRefs = instruments.map { it.ref }.toSet()
        val factIds = facts.map { it.id }.toSet()
        require(facts.all { it.accountRef == null || it.accountRef in accountRefs }) { "Fact references an unknown account" }
        require(facts.all { it.instrumentRef == null || it.instrumentRef in instrumentRefs }) {
            "Fact references an unknown instrument"
        }
        require(accounts.all { account -> account.factIds.distinct().size == account.factIds.size }) {
            "Account contains duplicate fact IDs"
        }
        require(accounts.all { account -> account.holdings.all { holding ->
            holding.factIds.distinct().size == holding.factIds.size
        } }) { "Holding contains duplicate fact IDs" }
        require(facts.all { fact -> fact.source != FactSource.CALC || fact.inputs.all(factIds::contains) }) {
            "Calculated fact references an unknown input fact"
        }
        require(accounts.all { account -> account.factIds.all(factIds::contains) }) { "Account references an unknown fact" }
        require(accounts.all { account -> account.holdings.all { holding ->
            (holding.instrumentRef == null || holding.instrumentRef in instrumentRefs) && holding.factIds.all(factIds::contains)
        } }) { "Holding references an unknown instrument or fact" }
    }
}
