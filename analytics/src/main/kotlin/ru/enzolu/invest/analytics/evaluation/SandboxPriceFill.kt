package ru.enzolu.invest.analytics.evaluation

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Advice
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.IssuedRecommendation
import ru.enzolu.invest.domain.port.SandboxPriceType
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.time.moscowDate

/** A receipt establishes the execution day only when submission and receipt bound the same Moscow day. */
class SandboxPriceFill private constructor(
    val date: LocalDate,
    val price: BigDecimal,
    val units: BigDecimal,
) {
    companion object {
        fun verified(issue: IssuedRecommendation, instrument: Instrument, orders: List<ShadowOrder>): SandboxPriceFill? {
            if (!issue.official) return null
            val order = orders.singleOrNull() ?: return null
            if (order.brokerOrderId.isNullOrBlank()) return null
            val draft = issue.draft
            val terms = draft.trade ?: return null
            val price = order.executedPrice ?: return null
            val received = order.receivedAt ?: return null
            val day = received.moscowDate()
            val side = if (draft.action == Advice.BUY) TradeSide.BUY else TradeSide.SELL
            val submitted = order.submittedLimit ?: return null
            val levels = terms.levels
            if (levels != null || terms.onEvent != null) {
                val confirmed = issue.officialTriggeredAt ?: return null
                val published = issue.officialTriggerPublishedAt ?: return null
                if (confirmed < terms.referenceAt || published < confirmed || published > order.createdAt) return null
            }
            val expectedLimit = when {
                levels == null -> terms.referenceRub
                side == TradeSide.BUY -> levels.max
                else -> levels.min
            } ?: return null
            if (submitted.compareTo(expectedLimit) != 0 || order.limitPrice.compareTo(expectedLimit) != 0 ||
                (side == TradeSide.BUY && price > submitted) || (side == TradeSide.SELL && price < submitted)
            ) return null
            // The sandbox account is intentionally independent of the source portfolio.
            if (order.recommendationRunId != issue.runId || order.instrumentUid != draft.uid ||
                order.issuedDate != terms.referenceAt.moscowDate() || order.side != side ||
                order.referencePrice.compareTo(terms.referenceRub) != 0 ||
                instrument.uid != draft.uid || instrument.ticker != draft.code || instrument.currency != CurrencyCode.RUB ||
                instrument.type !in setOf(InstrumentType.SHARE, InstrumentType.ETF) || terms.bond || order.bond ||
                order.submittedPriceType != SandboxPriceType.CURRENCY || !order.executedCurrency.equals("RUB", true) ||
                order.createdAt < terms.referenceAt || received < order.createdAt || day != order.createdAt.moscowDate() ||
                day !in issue.date..draft.validUntil || instrument.lot != terms.lotSize ||
                order.requestedLots != terms.lots.toLong() || order.executedLots <= 0 ||
                order.quantityUnits.compareTo(order.requestedLots.toBigDecimal() * terms.lotSize.toBigDecimal()) != 0
            ) return null
            val status = if (order.executedLots < order.requestedLots) ShadowOrderStatus.PARTIAL else ShadowOrderStatus.FILLED
            if (order.status != status) return null
            return SandboxPriceFill(day, price, order.executedLots.toBigDecimal() * terms.lotSize.toBigDecimal())
        }
    }
}
