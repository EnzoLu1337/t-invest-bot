package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.domain.policy.PolicyStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.time.MOSCOW

class CheckRenderer {
    private companion object {
        val MOSCOW_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
    }

    fun render(result: CheckResult): String = when (result) {
        is CheckResult.Rejected -> "<b>Проверка плана</b>\n⚠️ ${escapeHtml(result.reason)}"
        is CheckResult.Done -> renderDone(result)
    }

    private fun renderDone(done: CheckResult.Done): String = buildList {
        val outcome = done.result.outcomes.single()
        val trade = outcome.trade
        val buy = trade.side == TradeSide.BUY
        val action = if (buy) "Покупка" else "Продажа"
        val bond = done.instrument.type == InstrumentType.BOND
        val status = if (done.policyStatus == PolicyStatus.DRAFT) "черновик" else "утверждена"
        add("<b>Проверка сделки</b> · политика: $status")
        add("Счёт: ${escapeHtml(done.account.name)}")
        add("$action ${escapeHtml(done.instrument.ticker)} · 1 лот = ${trade.lotSize} шт.")
        fun quantity(lots: Int) = "$lots ${lotsLabel(lots)} · ${lots.toLong() * trade.lotSize} шт."
        add("Запрошено: ${quantity(trade.lots)}")
        if (outcome.status == TradeStatus.REDUCED) add("Допустимо: ${quantity(outcome.lots)}")
        val price = if (bond) "${RuFormat.number(done.priceUsed, 4)} % от номинала"
            else "${RuFormat.number(done.priceUsed, done.priceUsed.stripTrailingZeros().scale().coerceIn(2, 9))} ${done.instrument.currency.code} за штуку"
        val source = done.priceTime?.let { "на ${MOSCOW_TIME.format(it.atZone(MOSCOW))} МСК" } ?: "указана владельцем"
        add("Цена: $price · $source")

        if (outcome.status != TradeStatus.BLOCKED) {
            val gross = trade.unitPriceRub * trade.lotSize.toBigDecimal() * outcome.lots.toBigDecimal()
            val commission = (outcome.amountRub - gross).abs()
            add("")
            add("<b>Расчёт на ${quantity(outcome.lots)}</b>")
            add("${if (bond) "Сумма с НКД" else "Стоимость бумаг"}: ${rub(gross)}")
            add("Комиссия по политике: ${rub(commission)}")
            add("${if (buy) "К списанию" else "К получению"}: ${rub(outcome.amountRub)}")
            add("")
            add("<b>Сейчас → после сделки</b>")
            addAll(impact(done))
        }

        add("")
        add("<b>Ограничения</b>")
        if (!buy) {
            add("Продажа в пределах позиции, лимиты покупки не применяются.")
            if (outcome.status == TradeStatus.REDUCED) add("⚠️ В позиции меньше полных лотов, чем запрошено.")
        } else {
            done.context?.let { context ->
                val requested = trade.unitPriceRub * trade.lotSize.toBigDecimal() * trade.lots.toBigDecimal() *
                    (BigDecimal.ONE + context.limits.commissionRate.value)
                if (requested > done.before.cashRub && outcome.status == TradeStatus.REDUCED) {
                    add("⚠️ На весь запрос не хватает денег: нужно ${rub(requested)} с комиссией.")
                }
                if (outcome.status != TradeStatus.BLOCKED) addAll(buyChecks(done, context, bond))
            }
        }
        outcome.notes.forEach { add(note(it, done.context)) }
        add(when (outcome.status) {
            TradeStatus.ACCEPTED -> if (buy) "Итог: покупка допустима по проверенным правилам политики."
                else "Итог: для продажи достаточно бумаг."
            TradeStatus.REDUCED -> "Итог: допустим только меньший объём — ${quantity(outcome.lots)}."
            TradeStatus.BLOCKED -> "Итог: $action заблокирована. Портфель не меняется."
        })
        add("<i>Заявка не выставлялась.</i>")
    }.joinToString("\n")

    private fun impact(done: CheckResult.Done) = buildList {
        val before = done.before
        val after = done.result.after
        val uid = done.instrument.uid
        fun pieces(state: PortfolioState) = RuFormat.quantity(state.holdings.singleOrNull { it.uid == uid }?.pieces ?: BigDecimal.ZERO)
        add("Всего: ${rub(before.totalRub)} → ${rub(after.totalRub)}")
        add("Деньги: ${rub(before.cashRub)} → ${rub(after.cashRub)}")
        add("В позиции: ${pieces(before)} → ${pieces(after)} шт.")
        fun shares(label: String, amount: (PortfolioState) -> BigDecimal) {
            add("$label: ${share(amount(before), before)} → ${share(amount(after), after)}")
        }
        for (asset in AssetClass.entries) {
            val label = when (asset) {
                AssetClass.CASH -> "Доля денег"
                AssetClass.SHARES -> "Акции"
                AssetClass.BONDS -> "Облигации"
                AssetClass.FUNDS -> "Фонды"
            }
            shares(label) { state ->
                val cash = if (asset == AssetClass.CASH) state.cashRub else BigDecimal.ZERO
                cash + state.holdings.filter { assetClassOf(it.type) == asset }.sumOf { it.valueRub }
            }
        }
        shares("Доля позиции") { state -> state.holdings.filter { it.uid == uid }.sumOf { it.valueRub } }
        val profile = done.context?.profile ?: return@buildList
        when {
            done.instrument.type == InstrumentType.ETF || profile.governmentBond -> add("Лимит эмитента не применяется.")
            !profile.issuerKnown || profile.issuerGroup.value.startsWith("uid:") -> add("Группа эмитента: неизвестна")
            else -> shares("Группа эмитента") { state ->
                PolicyCheck.issuerGroups(state)[profile.issuerGroup.value].orEmpty().sumOf { it.valueRub }
            }
        }
    }

    private fun buyChecks(done: CheckResult.Done, context: CheckContext, bond: Boolean) = buildList {
        val limits = context.limits
        val profile = context.profile
        val liquidity = if (bond) limits.liquidity.bondsMinAvgDailyValueRub else limits.liquidity.sharesMinAvgDailyValueRub
        if (liquidity.signum() > 0) {
            val turnover = profile.averageTradedValue20?.let(::rub) ?: "нет данных"
            add("Средний оборот: $turnover · минимум ${rub(liquidity)}")
        } else add("Порог ликвидности не задан.")
        if (bond && !profile.governmentBond) {
            val rating = profile.rating?.value?.rating?.let { escapeHtml(it.toString()) } ?: "нет данных"
            add("Рейтинг выпуска: $rating · минимум ${limits.credit.corporateMinRating}")
        }
        if (done.result.after.totalRub.signum() > 0) {
            add("Остаток денег: ${percent(done.result.cashShareAfter)} · минимум ${percent(limits.minCashShareAfterPlan)}")
            add("Лимит позиции: ${percent(limits.positionShare.soft)}")
            if (done.instrument.type != InstrumentType.ETF && !profile.governmentBond && profile.issuerKnown &&
                !profile.issuerGroup.value.startsWith("uid:")) add("Лимит группы эмитента: ${percent(limits.issuerShare.soft)}")
        }
        done.result.trancheShare?.let { add("Доля покупки в деньгах до сделки: ${percent(it)} · лимит ${percent(limits.trancheShareOfCash.soft)}") }
    }

    private fun share(amount: BigDecimal, state: PortfolioState): String = if (state.totalRub.signum() <= 0) "нет данных"
        else percent(Ratio(amount.divide(state.totalRub, Ratio.SCALE, RoundingMode.HALF_EVEN)))

    private fun percent(value: Ratio) = RuFormat.percentValue(value.toPercent())
    private fun rub(value: BigDecimal) = "${RuFormat.number(value, 2)} ₽"

    private fun lotsLabel(lots: Int): String = when {
        lots % 100 in 11..14 -> "лотов"
        lots % 10 == 1 -> "лот"
        lots % 10 in 2..4 -> "лота"
        else -> "лотов"
    }

    private fun limitName(ref: LimitRef) = when (ref.key) {
        LimitKey.POSITION_SHARE -> "доля одной позиции"
        LimitKey.ISSUER_SHARE -> "доля группы эмитента"
        LimitKey.SECTOR_SHARE -> "доля сектора"
        LimitKey.TRANCHE_SHARE_OF_CASH -> "доля покупки в свободных деньгах"
        LimitKey.FACTOR_SHARE -> when (ref.tag) {
            FactorTag.BANKS -> "доля банков"
            FactorTag.RATE_SENSITIVE -> "доля чувствительных к ставке бумаг"
            FactorTag.EXPORTERS -> "доля экспортёров"
            FactorTag.OIL_EXPORTERS -> "доля экспортёров нефти"
            null -> "доля фактора риска"
        }
    }

    private fun note(value: ProFormaNote, context: CheckContext?): String = when (value) {
        is ReducedToLimit -> "⚠️ Превышен ${if (value.level == BreachLevel.SOFT) "мягкий" else "жёсткий"} лимит: ${limitName(value.limit)}."
        is OverrideUsed -> "⚠️ Использовано исключение: ${limitName(value.limit)}."
        is HardRuleBlock -> "⚠️ ${when (value.reason) {
            HardRule.FORBIDDEN_FEATURE -> "запрещённая характеристика облигации"
            HardRule.RATING_UNKNOWN -> "рейтинг неизвестен"
            HardRule.RATING_BELOW_MINIMUM -> "рейтинг ниже минимума политики"
            HardRule.ILLIQUID -> if (context?.profile?.averageTradedValue20 == null) "нет данных об обороте для проверки ликвидности"
                else "ликвидность ниже минимума политики"
            HardRule.QUALIFIED_ONLY -> "инструмент только для квалифицированных инвесторов"
            HardRule.FEATURES_UNKNOWN -> "характеристики облигации неизвестны"
            HardRule.FLOATER_SHARE -> "доля флоатеров выше лимита политики"
            HardRule.CORPORATE_ISSUER_SHARE -> "доля эмитента облигаций выше лимита политики"
            HardRule.NOT_ENOUGH_CASH -> "недостаточно денег даже на один лот с комиссией"
            HardRule.MIN_CASH_AFTER_PLAN -> "при большем объёме остаток денег ниже минимума политики"
            HardRule.NOTHING_TO_SELL -> "нет полных лотов для продажи"
        }}"
    }
}
