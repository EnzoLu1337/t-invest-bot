package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.time.moscowDate

data class ShadowOrderIntent(
    val idempotencyKey: String,
    val recommendationRunId: Long,
    val accountId: Long,
    val instrumentUid: InstrumentUid,
    val side: TradeSide,
    val quantityLots: Long,
    val quantityUnits: BigDecimal,
    val limitPriceRub: BigDecimal,
    val bond: Boolean,
    val referencePriceRub: BigDecimal,
    val issuedDate: java.time.LocalDate,
)

sealed interface ShadowOrderPlan {
    data class Accepted(val intent: ShadowOrderIntent) : ShadowOrderPlan
    data class Rejected(val reason: String) : ShadowOrderPlan
}

/** Creates sandbox-only order intents. It never calls a broker and never mutates a recommendation. */
object ShadowOrderPlanner {
    fun plan(
        recommendation: Recommendation,
        account: Account,
        existingKeys: Set<String> = emptySet(),
    ): ShadowOrderPlan {
        if (account.kind != AccountKind.SANDBOX_SHADOW) return ShadowOrderPlan.Rejected("ACCOUNT_KIND")
        val draft = recommendation.draft
        val terms = draft.trade ?: return ShadowOrderPlan.Rejected("NO_TRADE_TERMS")
        if (draft.blocks.isNotEmpty()) return ShadowOrderPlan.Rejected("BLOCKED")
        val side = when (draft.action) {
            Advice.BUY -> TradeSide.BUY
            Advice.SELL -> TradeSide.SELL
            else -> return ShadowOrderPlan.Rejected("UNSUPPORTED_ACTION")
        }
        val accountId = account.id ?: return ShadowOrderPlan.Rejected("ACCOUNT_NOT_PERSISTED")
        val key = "shadow:${recommendation.createdRunId}:${draft.uid.value}:$accountId"
        if (key in existingKeys) return ShadowOrderPlan.Rejected("DUPLICATE")
        if ((terms.levels != null || terms.onEvent != null) && recommendation.triggeredAt == null) {
            return ShadowOrderPlan.Rejected("TRIGGER_NOT_REACHED")
        }
        val levels = terms.levels
        val price = when {
            levels != null && side == TradeSide.BUY -> levels.max
            levels != null && side == TradeSide.SELL -> levels.min
            else -> terms.referenceRub
        } ?: return ShadowOrderPlan.Rejected("NO_LIMIT_PRICE")
        if (price.signum() <= 0) return ShadowOrderPlan.Rejected("INVALID_LIMIT_PRICE")
        val quantityLots = terms.lots.toLong()
        val quantity = quantityLots.toBigDecimal() * terms.lotSize.toBigDecimal()
        return ShadowOrderPlan.Accepted(ShadowOrderIntent(key, recommendation.createdRunId, accountId,
            draft.uid, side, quantityLots, quantity, price, terms.bond, terms.referenceRub,
            terms.referenceAt.moscowDate()))
    }
}
