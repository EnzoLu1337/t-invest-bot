package ru.enzolu.invest.digest.decision

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.BondQuoteBasis
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.TradeIdea
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.Universe
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.port.CandidateBuyBinding
import ru.enzolu.invest.domain.port.CandidatePromotion
import ru.enzolu.invest.domain.port.CandidatePromotionEvidence
import java.math.BigDecimal
import ru.enzolu.invest.analytics.policy.TradeEvidence

/** Recheck persisted screens against the active policy before emitting a review or a buy binding. */
internal fun Universe.allowsCandidate(type: InstrumentType, board: String?, qualifiedOnly: Boolean): Boolean {
    if (qualifiedOnly && !qualifiedInvestor || CurrencyCode.RUB !in currencies) return false
    return when (type) {
        InstrumentType.SHARE -> shares != "none"
        InstrumentType.ETF -> funds
        InstrumentType.BOND -> when (board) {
            "TQOB" -> "ofz" in bonds
            "TQCB" -> "corporate" in bonds
            else -> false
        }
        InstrumentType.CURRENCY -> false
    }
}

/** Local quote/profile context for an outside-portfolio candidate. */
data class CandidateBuyContext(
    val binding: CandidateBuyBinding,
    val evidence: CandidatePromotionEvidence,
    val instrument: Instrument,
    val profile: InstrumentProfile,
    val priceRub: BigDecimal,
    val benchmark: Fact? = null,
    val tradeEvidence: Map<String, TradeEvidence>,
    val facts: List<Fact> = emptyList(),
    val attributes: Map<String, String> = emptyMap(),
    val bondQuote: BondQuoteBasis? = null,
)

/** The index series board is validated before projecting market facts. A yield never substitutes for an index. */
internal fun DecisionRequest.tradeBenchmark(bond: Boolean, date: LocalDate): Fact? {
    val index = facts.singleOrNull { it.metric == FactMetric.INDEX_CLOSE &&
        it.dimension == (if (bond) "RGBITR" else "MCFTR") && it.date == date } ?: return null
    val value = index.value as? FactValue.Decimal ?: return null
    return index.takeIf { it.source == FactSource.MOEX_ISS && it.accountRef == null && it.instrumentRef == null &&
        value.unit == FactUnit.POINTS && value.amount.signum() > 0 }
}

/** A quote must describe the same ruble price used by local pro forma. */
internal fun CandidateBuyContext.hasCurrentQuote(at: Instant): Boolean {
    val quote = facts.singleOrNull { it.metric == FactMetric.CLOSE_TO } ?: return false
    val value = quote.value as? FactValue.Decimal ?: return false
    return quote.id in binding.evidenceIds && quote.accountRef == binding.accountRef &&
        quote.instrumentRef == binding.instrumentRef && quote.rubleClose() && value.amount.compareTo(priceRub) == 0 &&
        MarketCalendar.freshness(quote.date, at, instrument.type == InstrumentType.BOND) == Freshness.FRESH
}

internal fun Fact.positiveDecimal(source: FactSource, unit: FactUnit): Boolean =
    this.source == source && (value as? FactValue.Decimal)?.let { it.unit == unit && it.amount.signum() > 0 } == true

private fun Fact.inFundamentalWindow(asOf: LocalDate) = date in asOf.minusDays(7)..asOf

/** Weekly broker observations and session prices do not share a calendar-day cutoff. */
internal fun Fact.currentForCandidate(asOf: LocalDate, expectedClose: LocalDate): Boolean = when (metric) {
    FactMetric.PE_RATIO, FactMetric.DIVIDEND_YIELD -> source == FactSource.TINVEST && inFundamentalWindow(asOf)
    FactMetric.CLOSE_TO, FactMetric.BOND_YIELD, FactMetric.CURVE_YIELD ->
        source == FactSource.MOEX_ISS && date == expectedClose && date <= asOf
    else -> date in asOf.minusDays(2)..asOf
}

internal fun Fact.shareValuation(asOf: LocalDate): Boolean =
    inFundamentalWindow(asOf) && when (metric) {
        FactMetric.PE_RATIO -> positiveDecimal(FactSource.TINVEST, FactUnit.RATIO)
        FactMetric.DIVIDEND_YIELD -> positiveDecimal(FactSource.TINVEST, FactUnit.PERCENT)
        else -> false
    }

internal fun Fact.rubleClose(): Boolean =
    metric == FactMetric.CLOSE_TO && positiveDecimal(FactSource.MOEX_ISS, FactUnit.RUB_PER_UNIT) &&
        (value as FactValue.Decimal).currency == CurrencyCode.RUB

/** Require both yields in the valuation itself, even when the remaining thesis cites all bound facts. */
private fun List<Fact>.candidateBondValuation(binding: CandidateBuyBinding, closeDate: LocalDate): Set<String>? {
    val yields = filter { it.id in binding.evidenceIds && it.date == closeDate &&
        it.positiveDecimal(FactSource.MOEX_ISS, FactUnit.PERCENT) }
    val issue = yields.singleOrNull { it.metric == FactMetric.BOND_YIELD } ?: return null
    val curve = yields.singleOrNull { it.metric == FactMetric.CURVE_YIELD } ?: return null
    if ((curve.dimension?.toIntOrNull() ?: 0) <= 0) return null
    return setOf(issue.id, curve.id)
}

/**
 * Binds a model BUY to one screened candidate before any local trade planning.
 * The screen itself never satisfies this boundary. Identity, account scope and
 * every cited fact still have to match the local request.
 */
internal object CandidateBuyAdmission {
    sealed interface Result {
        data class Accepted(val binding: CandidateBuyBinding, val idea: TradeIdea, val valuationIds: Set<String>) : Result
        data class Rejected(val reason: String) : Result
    }

    fun admit(request: DecisionRequest, binding: CandidateBuyBinding, evidence: CandidatePromotionEvidence,
        idea: TradeIdea, instrumentType: InstrumentType = InstrumentType.SHARE, asOf: LocalDate? = null): Result {
        if (request.policy.status != ru.enzolu.invest.domain.policy.PolicyStatus.APPROVED ||
            binding.instrumentRef !in request.candidateInstrumentRefs) return Result.Rejected("buy-not-admitted")
        val guard = CandidatePromotion.admitBuy(binding, evidence)
        if (guard !is ru.enzolu.invest.domain.port.CandidatePromotionResult.BoundBuy)
            return Result.Rejected((guard as? ru.enzolu.invest.domain.port.CandidatePromotionResult.Rejected)?.reason
                ?: "buy-not-admitted")
        if (idea.side != ru.enzolu.invest.domain.policy.TradeSide.BUY) return Result.Rejected("buy-required")
        if (idea.accountRef != binding.accountRef) return Result.Rejected("account-mismatch")
        if (idea.instrumentRef != binding.instrumentRef) return Result.Rejected("instrument-mismatch")
        if (idea.lots <= 0 || idea.maxBudgetRub.signum() <= 0) return Result.Rejected("trade-size-required")
        if (instrumentType == InstrumentType.BOND &&
            (idea.levels != null || idea.onEvent != null || idea.invalidateOn != null))
            return Result.Rejected("bond-conditions-unsupported")
        if (!DecisionValidator.validTradeText(request, idea)) return Result.Rejected("trade-evidence-invalid")
        val facts = request.facts.associateBy { it.id }
        if (binding.evidenceIds.any { it !in facts }) return Result.Rejected("binding-evidence-missing")
        if (binding.evidenceIds.any { id ->
                val fact = facts.getValue(id)
                (fact.accountRef != null && fact.accountRef != binding.accountRef) ||
                    (fact.instrumentRef != null && fact.instrumentRef != binding.instrumentRef)
            }) return Result.Rejected("binding-evidence-scope")
        val cited = idea.statements.flatMap { it.evidence }.toSet()
        if (!cited.containsAll(binding.evidenceIds)) return Result.Rejected("binding-evidence-uncited")
        val close = binding.evidenceIds.map(facts::getValue).singleOrNull { it.metric == FactMetric.CLOSE_TO }
            ?: return Result.Rejected("price-required")
        val today = asOf ?: close.date
        val valuation = idea.valuation?.evidence.orEmpty().distinct().mapNotNull(facts::get).filter {
            it.accountRef == binding.accountRef && it.instrumentRef == binding.instrumentRef
        }
        val proof = when (instrumentType) {
            InstrumentType.SHARE -> valuation.filter { it.shareValuation(today) }.map { it.id }.toSet()
                .ifEmpty { return Result.Rejected("share-valuation-required") }
            InstrumentType.ETF -> if (close in valuation && close.rubleClose()) setOf(close.id)
                else return Result.Rejected("fund-close-evidence-required")
            InstrumentType.BOND -> valuation.candidateBondValuation(binding, close.date)
                ?: return Result.Rejected("bond-yield-evidence-required")
            InstrumentType.CURRENCY -> return Result.Rejected("buy-not-admitted")
        }
        if (!close.rubleClose() || close.date > today ||
            close.instrumentRef != binding.instrumentRef || close.accountRef != binding.accountRef)
            return Result.Rejected("price-required")
        if (request.tradeBenchmark(instrumentType == InstrumentType.BOND, close.date) == null)
            return Result.Rejected("benchmark-required")
        return Result.Accepted(binding, idea, proof)
    }
}
