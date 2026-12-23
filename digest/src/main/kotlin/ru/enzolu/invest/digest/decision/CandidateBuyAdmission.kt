package ru.enzolu.invest.digest.decision

import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.TradeIdea
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.port.CandidateBuyBinding
import ru.enzolu.invest.domain.port.CandidatePromotion
import ru.enzolu.invest.domain.port.CandidatePromotionEvidence
import java.math.BigDecimal
import ru.enzolu.invest.analytics.policy.TradeEvidence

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
)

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
        idea: TradeIdea, instrumentType: InstrumentType? = null): Result {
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
        return Result.Accepted(binding, idea)
    }
}
