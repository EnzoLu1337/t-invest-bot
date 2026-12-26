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
    return quote.id in binding.evidenceIds && quote.source == FactSource.MOEX_ISS &&
        value.currency == CurrencyCode.RUB && value.unit == FactUnit.RUB_PER_UNIT &&
        priceRub.signum() > 0 && value.amount.compareTo(priceRub) == 0 &&
        MarketCalendar.freshness(quote.date, at, instrument.type == InstrumentType.BOND) == Freshness.FRESH
}

/**
 * Binds a model BUY to one screened candidate before any local trade planning.
 * The screen itself never satisfies this boundary. Identity, account scope and
 * every cited fact still have to match the local request.
 */
internal object CandidateBuyAdmission {
    sealed interface Result {
        data class Accepted(val binding: CandidateBuyBinding, val idea: TradeIdea) : Result
        data class Rejected(val reason: String) : Result
    }

    fun admit(request: DecisionRequest, binding: CandidateBuyBinding, evidence: CandidatePromotionEvidence,
        idea: TradeIdea, instrumentType: InstrumentType = InstrumentType.SHARE): Result {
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
        if (instrumentType == InstrumentType.BOND) {
            val bondEvidence = binding.evidenceIds.mapNotNull(facts::get)
            if (bondEvidence.none { it.metric == ru.enzolu.invest.domain.digest.FactMetric.BOND_YIELD &&
                    it.source == ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS &&
                    (it.value as? FactValue.Decimal)?.amount?.signum() == 1 } ||
                bondEvidence.none { it.metric == ru.enzolu.invest.domain.digest.FactMetric.CURVE_YIELD &&
                    it.source == ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS &&
                    (it.value as? FactValue.Decimal)?.amount?.signum() == 1 }) {
                return Result.Rejected("bond-yield-evidence-required")
            }
        }
        if (instrumentType == InstrumentType.ETF) {
            if (binding.evidenceIds.mapNotNull(facts::get).none { fact ->
                    fact.metric == ru.enzolu.invest.domain.digest.FactMetric.CLOSE_TO &&
                        fact.source == ru.enzolu.invest.domain.digest.FactSource.MOEX_ISS &&
                        (fact.value as? FactValue.Decimal)?.let { it.unit == ru.enzolu.invest.domain.digest.FactUnit.RUB_PER_UNIT &&
                            it.currency == ru.enzolu.invest.domain.money.CurrencyCode.RUB && it.amount.signum() > 0 } == true
                }) return Result.Rejected("fund-close-evidence-required")
        }
        val close = binding.evidenceIds.mapNotNull(facts::get).singleOrNull { it.metric == FactMetric.CLOSE_TO }
            ?: return Result.Rejected("price-required")
        val price = close.value as? FactValue.Decimal
        if (close.source != FactSource.MOEX_ISS || price?.unit != FactUnit.RUB_PER_UNIT ||
            price.currency != CurrencyCode.RUB || price.amount.signum() <= 0 ||
            close.instrumentRef != binding.instrumentRef || close.accountRef != binding.accountRef)
            return Result.Rejected("price-required")
        if (request.tradeBenchmark(instrumentType == InstrumentType.BOND, close.date) == null)
            return Result.Rejected("benchmark-required")
        return Result.Accepted(binding, idea)
    }
}
