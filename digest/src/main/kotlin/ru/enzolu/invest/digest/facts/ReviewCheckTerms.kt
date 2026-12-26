package ru.enzolu.invest.digest.facts

import ru.enzolu.invest.domain.digest.BondQuoteBasis
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.time.moscowDate

internal fun DigestInput.forCheck(row: ReviewCandidate, decisions: List<ReviewDecision>): ReviewCandidate {
    val decision = decisions.singleOrNull {
        it.accountRef == row.accountRef && (it.instrumentRef == row.instrumentRef ||
            it.action == ReviewAction.REPLACE && it.replacementInstrumentRef == row.instrumentRef)
    }
    val side = when (decision?.action) {
        ReviewAction.BUY -> TradeSide.BUY
        ReviewAction.SELL -> TradeSide.SELL
        ReviewAction.REPLACE -> if (decision.instrumentRef == row.instrumentRef) TradeSide.SELL else TradeSide.BUY
        else -> null
    }
    return forCheck(row, side)
}

/** The local assessment takes precedence over screening defaults, including when it refused a trade. */
internal fun DigestInput.forCheck(row: ReviewCandidate, side: TradeSide?): ReviewCandidate {
    val display = row.copy(attributes = row.attributes - "proposedLots" - "exampleLots" - "checkPrice")
    if (side == null) return display
    val account = accountRefsById.entries.singleOrNull { it.value == row.accountRef }?.key ?: return display
    val sync = analyses[row.accountRef]?.sync?.takeIf { it.snapshot.accountId == account } ?: return display
    val context = candidateBuyContexts[row.instrumentRef]
    val uid = instrumentUids[row.instrumentRef] ?: context?.binding?.uid ?: return display
    val instrument = if (row.held) sync.instruments[uid] else context?.takeIf {
        it.binding.accountId == account && it.binding.accountRef == row.accountRef && it.binding.uid == uid
    }?.instrument
    if (instrument == null || instrument.uid != uid || instrument.ticker != row.code) return display
    if (tradeReviews.any { it.uid == uid && (it.kind == ReviewKind.CANCELLED || it.kind == ReviewKind.UNCHANGED) }) {
        return display
    }
    val proposal = recommendations.singleOrNull { it.uid == uid } ?: return display
    if (proposal.code != row.code || proposal.action.name != side.name) return display
    val terms = proposal.trade
    if (terms == null) {
        // A review-only leg may already have an explicit preview. Never invent missing terms or
        // interpret an untyped bond price as clean points.
        if (proposal.blocks != setOf("REVIEW_ACTION") && proposal.blocks != setOf("REPLACEMENT_PENDING")) return display
        val example = row.attributes["proposedLots"] ?: return display
        if (instrument.type == InstrumentType.BOND) {
            val proof = context?.bondQuote ?: return display
            val price = row.attributes["checkPrice"]?.toBigDecimalOrNull() ?: return display
            if (!proof.hasSameTerms(instrument) || !proof.matches(uid, row.code, sheet.date, context.priceRub) ||
                proof.cleanPoints.compareTo(price) != 0) return display
        }
        return row.copy(attributes = row.attributes - "proposedLots" + ("exampleLots" to example))
    }
    if (terms.accountRef != row.accountRef || terms.accountId != account || terms.lotSize != instrument.lot ||
        terms.bond != (instrument.type == InstrumentType.BOND)) return display
    val price = if (terms.bond) {
        terms.bondQuote?.takeIf {
            it.hasSameTerms(instrument) && it.matches(uid, row.code, terms.referenceAt.moscowDate(), terms.referenceRub)
        }?.cleanPoints ?: return display
    } else {
        (if (side == TradeSide.BUY) terms.levels?.max else terms.levels?.min) ?: terms.referenceRub
    }
    if (display.attributes.size > 22 || price.scale() !in 0..9 || price.precision() - price.scale() > 15) return display
    return display.copy(attributes = display.attributes + mapOf(
        "proposedLots" to terms.lots.toString(), "checkPrice" to price.toPlainString(),
    ))
}

private fun BondQuoteBasis.hasSameTerms(instrument: Instrument): Boolean {
    val nominal = instrument.nominal ?: return false
    return board == instrument.classCode && nominal.currency == CurrencyCode.RUB &&
        nominal.amount.compareTo(nominalRub) == 0
}
