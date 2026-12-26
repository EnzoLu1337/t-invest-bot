package ru.enzolu.invest.digest.review

import ru.enzolu.invest.digest.decision.hasSellEvidence
import ru.enzolu.invest.digest.decision.heldValuation
import ru.enzolu.invest.digest.decision.withheldReviewLabel
import ru.enzolu.invest.digest.facts.DigestInput
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.DividendSignal
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.TradeTerms
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.review.ReviewAction

/** Project the local outcome once. Never infer terms from a model opinion or a check preview. */
internal fun DigestInput.tradeAssessment(model: DecisionSet): List<String> = buildList {
    val replacements = model.review.filter { it.action == ReviewAction.REPLACE }
    val linked = replacements.flatMap { listOfNotNull(it.instrumentRef, it.replacementInstrumentRef) }.toSet()
    if (linked.isNotEmpty()) add("Замена требует совместной проверки обеих бумаг. Отдельные сделки не подтверждены.")
    val proposed = model.trades.map { Triple(it.accountRef, it.instrumentRef, it.side) }
    val opinions = model.review.mapNotNull {
        val side = when (it.action) {
            ReviewAction.BUY -> TradeSide.BUY
            ReviewAction.SELL -> TradeSide.SELL
            else -> return@mapNotNull null
        }
        Triple(it.accountRef, it.instrumentRef, side)
    }
    for (key in (proposed + opinions).distinct()) {
        val (account, ref, side) = key
        if (ref in linked) continue
        val uid = instrumentUids[ref] ?: candidateBuyContexts[ref]?.binding?.uid
        val draft = recommendations.singleOrNull { it.uid == uid && it.action.name == side.name }
        val code = draft?.code ?: sheet.instruments.singleOrNull { it.ref == ref }?.code ?: "Бумага"
        val title = if (side == TradeSide.BUY) "Покупка" else "Продажа"
        val label = listOfNotNull(title, code, account.takeIf { a -> sheet.accounts.any { it.ref == a } }).joinToString(" · ")
        val review = tradeReviews.singleOrNull { it.uid == uid }?.kind
        val terms = draft?.trade
        val line = when {
            key !in proposed -> "идея без условий сделки. Пример для проверки не задаёт объём."
            review == ReviewKind.CANCELLED -> "предложена отмена прежней рекомендации."
            review == ReviewKind.UNCHANGED -> "повтор прежней рекомендации без новых условий."
            draft == null -> "не удалось однозначно проверить предложение."
            draft.blocks.isNotEmpty() -> "проверка не пройдена · " + draft.blocks.sorted()
                .map { describeBlock(it, side) }.distinct().joinToString(", ")
            terms == null || terms.accountRef != account || accountRefsById[terms.accountId] != account ||
                accountRefsById.values.count { it == account } != 1 -> "условия сделки не подтверждены."
            else -> terms.describe(draft)
        }
        add("$label · $line")
    }
    if (isEmpty()) {
        val observations = model.review.all { it.action == ReviewAction.WATCH } &&
            (model.review.isNotEmpty() || model.watch.isNotEmpty())
        add(if (observations) "Только наблюдения. Предложений купить или продать нет."
            else "Предложений купить или продать нет.")
    }
}

private fun TradeTerms.describe(draft: RecommendationDraft) = buildList {
    add("локальный расчёт")
    add("лотов $lots" + if (lots == requestedLots) "" else " из $requestedLots")
    add("сумма с комиссией ${RuFormat.number(amountRub, 2)} ₽")
    val bounds = levels
    val range = bounds?.min
    if (range != null) add("вход ${RuFormat.quantity(range)}–${RuFormat.quantity(requireNotNull(bounds.max))} ₽")
    else add("ориентир ${RuFormat.quantity(referenceRub)} ₽" + if (bond) " с НКД" else "")
    onEvent?.let { add("вход при событии «${it.label()}»") }
    levels?.below?.let { add("отмена ниже ${RuFormat.quantity(it)} ₽") }
    levels?.above?.let { add("отмена выше ${RuFormat.quantity(it)} ₽") }
    invalidateOn?.let { add("отмена при событии «${it.label()}»") }
    add("до ${RuFormat.date(draft.validUntil)}")
    add("горизонт ${draft.thesis.horizonDays} дн.")
}.joinToString(" · ")

private fun DividendSignal.label() = when (this) {
    DividendSignal.CUT -> "снижение дивидендов"
    DividendSignal.RAISED -> "повышение дивидендов"
    DividendSignal.CANCELLED -> "отмена дивидендов"
}

private fun describeBlock(block: String, side: TradeSide) = when (block) {
    "ACCOUNT", "CANDIDATE_account-mismatch" -> "нужна сверка счёта и операций"
    "CANDIDATE_share-valuation-required" -> "нужен P/E или дивидендная доходность этой акции"
    "CANDIDATE_bond-conditions-unsupported" -> "для облигаций недоступны ценовые уровни и дивидендные условия"
    "CANDIDATE_bond-yield-evidence-required" -> "не подтверждены доходность выпуска и ориентир ОФЗ"
    "CANDIDATE_fund-close-evidence-required" -> "нужна цена закрытия этого фонда в рублях"
    "VALUATION" -> "недостаточно данных для оценки бумаги"
    "EVIDENCE" -> if (side == TradeSide.SELL) "проверьте обоснование и превышение лимита по этой позиции"
        else "недостаточно подтверждающих фактов"
    "ACTIVE" -> "есть действующая рекомендация"
    "REPEAT", "BUY_INTERVAL" -> "не выполнены условия повторной покупки"
    "REVIEW" -> "не подтверждён пересмотр прежней рекомендации"
    "EVENT" -> "не подтверждены условия события"
    "PRICE", "CANDIDATE_price-required", "CANDIDATE_benchmark-required" -> "не подтверждены параметры цены или индекса"
    "DUPLICATE" -> "есть несколько предложений по одной бумаге"
    "BUDGET", "SIZE", "CANDIDATE_trade-size-required" -> "проверьте объём, бюджет и комиссию"
    "EXPIRED" -> "истёк срок"
    "CONFIDENCE" -> "уверенность ниже порога политики"
    "COUNTERARGUMENT" -> "нет подтверждённого контраргумента"
    "CATALYST" -> "не выполнены условия покупки до события"
    "AVERAGING" -> "не подтверждены условия усреднения"
    "POLICY" -> "не пройдены ограничения портфеля"
    else -> "нет достаточных данных для допуска сделки"
}


/** Describe available inputs only. A missing fact is not evidence that the model proposed a trade. */
internal fun DigestInput.observationCoverage(model: DecisionSet, request: DecisionRequest): List<String> =
    model.review.filter { it.action == ReviewAction.WATCH || it.action == ReviewAction.HOLD }.mapNotNull { item ->
        val ref = item.instrumentRef
        val account = item.accountRef
        val requestedCode = request.instrumentCodes[ref] ?: return@mapNotNull null
        val code = requestedCode.ifBlank { withheldReviewLabel(request, account, ref) ?: return@mapNotNull null }
        if (ref !in request.heldInstrumentRefs) {
            val check = if (ref in request.candidateInstrumentRefs) "допущена к оценке покупки" else "только для наблюдения"
            return@mapNotNull "$code · $account · новая бумага, $check."
        }
        if (sheet.accounts.singleOrNull { it.ref == account }?.holdings?.none { it.instrumentRef == ref } != false)
            return@mapNotNull null
        val type = request.instrumentTypes[ref]
        val buy = when {
            type == null -> "тип бумаги не подтверждён"
            heldValuation(request, account, ref, type).isNotEmpty() -> "есть показатели для оценки покупки"
            type == InstrumentType.SHARE -> "нет свежего P/E или дивидендной доходности"
            type == InstrumentType.BOND -> "для оценки нужны доходность выпуска и сопоставимая ставка ОФЗ"
            type == InstrumentType.ETF -> "для фонда в портфеле нет проверенной оценки покупки"
            else -> "оценка покупки недоступна"
        }
        val sell = if (hasSellEvidence(request, account, ref)) "есть превышение лимита по позиции"
            else "превышение лимита по позиции не подтверждено"
        val restriction = if (requestedCode.isBlank()) "тикер скрыт от ИИ, расчёт сделки недоступен · " else ""
        "$code · $account · $restriction$buy · $sell."
    }
