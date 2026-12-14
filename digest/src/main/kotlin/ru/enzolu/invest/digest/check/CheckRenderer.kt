package ru.enzolu.invest.digest.check

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.policy.*
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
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

    fun summary(done: CheckResult.Done) = renderDone(done, compact = true)

    private fun renderDone(done: CheckResult.Done, compact: Boolean = false): String = buildList {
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
        if (outcome.status == TradeStatus.REDUCED) add("⚠️ <b>Допустимо: ${quantity(outcome.lots)}</b>")
        val context = done.context
        context?.inspection?.maximum?.outcomes?.single()?.lots?.let { max ->
            val label = when {
                max == Int.MAX_VALUE -> "Предел ввода, доступно не менее"
                buy -> "Максимум по политике"
                else -> "Доступно для продажи"
            }
            add("$label: $max ${lotsLabel(max)}")
        }
        val price = if (bond) "${RuFormat.number(done.priceUsed, done.priceUsed.stripTrailingZeros().scale().coerceIn(4, 9))} % от номинала"
            else "${RuFormat.number(done.priceUsed, done.priceUsed.stripTrailingZeros().scale().coerceIn(2, 9))} ${done.instrument.currency.code} за штуку"
        val source = done.priceTime?.let { "на ${MOSCOW_TIME.format(it.atZone(MOSCOW))} МСК" } ?: "указана владельцем"
        add("Цена: $price · $source")

        if (outcome.status != TradeStatus.BLOCKED) {
            val gross = trade.unitPriceRub * trade.lotSize.toBigDecimal() * outcome.lots.toBigDecimal()
            val commission = (outcome.amountRub - gross).abs()
            add("")
            add("<b>Расчёт на ${quantity(outcome.lots)}</b>")
            context?.bondCost?.let { cost ->
                val count = outcome.lots.toBigDecimal() * trade.lotSize.toBigDecimal()
                add("Номинал за бумагу: ${RuFormat.money(requireNotNull(done.instrument.nominal))}")
                add("Чистая стоимость: ${rub(cost.cleanRub * count)}")
                add("НКД: ${rub(cost.accruedRub * count)}")
            }
            add("${if (bond) "Сумма с НКД" else "Стоимость бумаг"}: ${rub(gross)}")
            add("Комиссия по политике: ${rub(commission)}")
            add("${if (buy) "К списанию" else "К получению"}: ${rub(outcome.amountRub)}")
            add("")
            add("<b>Сейчас → после сделки</b>")
            addAll(impact(done, compact))
            val delta = done.result.after.totalRub - done.before.totalRub
            if (!buy) add("Цена продажи относительно оценки: ${signed(delta + commission)}")
            add("Изменение счёта: ${signed(delta)} (с учётом комиссии)")
        }

        add("")
        add("<b>Ограничения</b>")
        if (!buy) {
            add("Учитываются только полные лоты в позиции, лимиты покупки не применяются.")
            if (outcome.status == TradeStatus.REDUCED) add("⚠️ В позиции меньше полных лотов, чем запрошено.")
        } else if (context != null) {
            addAll(CheckLimits(done, context).lines(compact))
        }
        if (context == null || context.inspection.requestedCost == null) {
            outcome.notes.filterIsInstance<HardRuleBlock>().forEach { add(hardBlock(it.reason, context)) }
        }
        add(when (outcome.status) {
            TradeStatus.ACCEPTED -> if (buy) "Итог: покупка допустима по проверенным правилам политики."
                else "Итог: для продажи достаточно бумаг."
            TradeStatus.REDUCED -> "Итог: допустим только меньший объём."
            TradeStatus.BLOCKED -> "Итог: $action заблокирована. Портфель не меняется."
        })
        add("<i>Заявка не выставлялась.</i>")
    }.joinToString("\n")

    private fun impact(done: CheckResult.Done, compact: Boolean) = buildList {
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
        if (!compact) for (asset in AssetClass.entries) {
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
            else -> {
                fun members(state: PortfolioState) = PolicyCheck.issuerGroups(state)[profile.issuerGroup.value].orEmpty()
                shares("Группа эмитента") { state -> members(state).sumOf { it.valueRub } }
                if (!compact) {
                    val original = members(before).map { it.uid }.toSet()
                    val remaining = members(after).map { it.uid }.toSet()
                    fun names(ids: Set<InstrumentUid>) = ids.map {
                        escapeHtml(done.context.tickers[it] ?: "нет тикера")
                    }.sorted().joinToString().ifEmpty { "нет бумаг" }
                    add("Состав группы: ${names(original)}" + if (remaining != original) " → ${names(remaining)}" else "")
                }
            }
        }
    }

    private fun signed(value: BigDecimal) = RuFormat.signedMoney(Money(value, CurrencyCode.RUB))

    private fun share(amount: BigDecimal, state: PortfolioState): String = if (state.totalRub.signum() <= 0) "нет данных"
        else percent(Ratio(amount.divide(state.totalRub, Ratio.SCALE, RoundingMode.HALF_EVEN)))

    private fun percent(value: Ratio) = RuFormat.percentValue(value.toPercent())
    private fun rub(value: BigDecimal) = "${RuFormat.number(value, 2)} ₽"

    private fun hardBlock(reason: HardRule, context: CheckContext?): String = "⚠️ Жёсткое ограничение: ${when (reason) {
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

internal fun lotsLabel(lots: Int): String = when {
    lots % 100 in 11..14 -> "лотов"
    lots % 10 == 1 -> "лот"
    lots % 10 in 2..4 -> "лота"
    else -> "лотов"
}
