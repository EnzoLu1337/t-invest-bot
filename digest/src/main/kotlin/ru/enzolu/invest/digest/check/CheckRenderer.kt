package ru.enzolu.invest.digest.check

import java.time.Instant
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.render.RuFormat
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.analytics.policy.*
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
        add("<b>Проверка плана</b> · ${if (done.policyStatus == PolicyStatus.DRAFT) "черновик" else "утверждена"}")
        val trade = done.result.outcomes.firstOrNull()?.trade
        val action = if (trade?.side == TradeSide.BUY) "Покупка" else "Продажа"
        val requestedLots = trade?.lots ?: 0
        add("$action ${escapeHtml(done.instrument.ticker)} · $requestedLots ${lotsLabel(requestedLots)}")
        val price = if (done.instrument.type == InstrumentType.BOND) {
            "${RuFormat.number(done.priceUsed, 4)} % от номинала"
        } else {
            "${RuFormat.number(done.priceUsed, 2)} ${done.instrument.currency.code} за штуку"
        }
        val priceTime = done.priceTime?.let { " · на ${MOSCOW_TIME.format(it.atZone(MOSCOW))} МСК" }
            ?: " · указана владельцем"
        add("Цена: $price$priceTime")
        add("Сейчас: ${RuFormat.number(done.before.totalRub, 2)} ₽ · деньги ${RuFormat.number(done.before.cashRub, 2)} ₽")
        add("После плана: ${RuFormat.number(done.result.after.totalRub, 2)} ₽ · деньги ${RuFormat.number(done.result.after.cashRub, 2)} ₽")
        done.result.outcomes.forEach { outcome ->
            val label = when (outcome.status) {
                TradeStatus.ACCEPTED -> "принято ${outcome.lots} ${lotsLabel(outcome.lots)}"
                TradeStatus.REDUCED -> "уменьшено до ${outcome.lots} ${lotsLabel(outcome.lots)}"
                TradeStatus.BLOCKED -> "заблокировано"
            }
            add("Итог: $label")
            outcome.notes.forEach { add(note(it)) }
        }
    }.joinToString("\n")

    private fun lotsLabel(lots: Int): String = when {
        lots % 100 in 11..14 -> "лотов"
        lots % 10 == 1 -> "лот"
        lots % 10 in 2..4 -> "лота"
        else -> "лотов"
    }

    private fun note(value: ProFormaNote): String = when (value) {
        is ReducedToLimit -> "⚠️ Уменьшено до лимита ${escapeHtml(value.limit.key.key)} (${if (value.level == BreachLevel.SOFT) "мягкий" else "жёсткий"})"
        is OverrideUsed -> "⚠️ Использовано исключение для лимита ${escapeHtml(value.limit.key.key)}"
        is HardRuleBlock -> "⚠️ ${when (value.reason) {
            HardRule.FORBIDDEN_FEATURE -> "запрещённая характеристика облигации"
            HardRule.RATING_UNKNOWN -> "рейтинг неизвестен"
            HardRule.RATING_BELOW_MINIMUM -> "рейтинг ниже минимума политики"
            HardRule.ILLIQUID -> "ликвидность ниже минимума политики"
            HardRule.QUALIFIED_ONLY -> "инструмент только для квалифицированных инвесторов"
            HardRule.FEATURES_UNKNOWN -> "характеристики облигации неизвестны"
            HardRule.FLOATER_SHARE -> "доля флоатеров выше лимита политики"
            HardRule.CORPORATE_ISSUER_SHARE -> "доля эмитента облигаций выше лимита политики"
            HardRule.NOT_ENOUGH_CASH -> "недостаточно денег"
            HardRule.MIN_CASH_AFTER_PLAN -> "после плана останется меньше минимальной доли денег"
            HardRule.NOTHING_TO_SELL -> "нет лотов для продажи"
        }}"
    }
}
