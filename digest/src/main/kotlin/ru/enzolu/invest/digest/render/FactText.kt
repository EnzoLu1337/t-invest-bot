package ru.enzolu.invest.digest.render

import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

private val FACT_REFERENCE = Regex("\\[F[1-9][0-9]*]")

internal fun expandFactText(statement: EvidenceStatement, valueFor: (String) -> String?): String {
    val references = FACT_REFERENCE.findAll(statement.text).toList()
    val expanded = buildString(statement.text.length) {
        var cursor = 0
        references.forEachIndexed { index, match ->
            append(statement.text, cursor, match.range.first)
            if (index > 0 && match.range.first == references[index - 1].range.last + 1) append(" · ")
            val id = match.value.substring(1, match.value.length - 1)
            append(id.takeIf { it in statement.evidence }?.let(valueFor) ?: "нет данных")
            cursor = match.range.last + 1
        }
        append(statement.text, cursor, statement.text.length)
    }
    return localizeTechnicalMetricNames(expanded)
}

private fun localizeTechnicalMetricNames(text: String): String = text
    .replace("FLOW_ADJUSTED_CHANGE", "изменение стоимости без переводов")
    .replace("VALUE_CHANGE", "изменение стоимости")
    .replace("NET_EXTERNAL_FLOW", "чистый поток переводов")

internal fun formatValue(fact: Fact): String = when (val value = fact.value) {
    is FactValue.Day -> RuFormat.date(value.date)
    is FactValue.Decimal -> when (value.unit) {
        FactUnit.MONEY -> RuFormat.money(Money(value.amount, requireNotNull(value.currency)))
        FactUnit.RUB_PER_UNIT -> {
            val unit = if (fact.metric == FactMetric.CLOSE_TO && value.currency == CurrencyCode.RUB) "бумагу"
                else value.currency.toString()
            "${RuFormat.number(value.amount, 4)} ₽ за $unit"
        }
        FactUnit.PIECES -> RuFormat.quantity(value.amount)
        FactUnit.POINTS -> RuFormat.number(value.amount, 2)
        FactUnit.PERCENT -> RuFormat.percentValue(value.amount)
        FactUnit.PERCENT_POINTS -> RuFormat.pp(Pp(value.amount))
        FactUnit.RATIO -> when (fact.metric) {
            FactMetric.TWR, FactMetric.MCFTR_RETURN, FactMetric.POLICY_RETURN,
            FactMetric.CURRENT_DRAWDOWN, FactMetric.MAX_DRAWDOWN -> RuFormat.performance(Ratio(value.amount))
            FactMetric.PE_RATIO -> RuFormat.number(value.amount, 2)
            FactMetric.DIVIDEND_YIELD -> RuFormat.percentValue(value.amount)
            else -> RuFormat.percent(Ratio(value.amount))
        }
        FactUnit.YEARS -> RuFormat.number(value.amount, 2)
        FactUnit.DATE -> error("Decimal date facts are forbidden")
    }
}

internal fun observationFactLabel(fact: Fact): String = when (fact.metric) {
    FactMetric.BOND_YIELD -> "Доходность выпуска на Мосбирже"
    FactMetric.MARKET_VALUE -> "Стоимость позиции"
    FactMetric.TOTAL -> "Портфель"
    FactMetric.CASH -> "Деньги"
    FactMetric.QUANTITY -> "Количество"
    FactMetric.CLOSE_CHANGE -> "Изменение цены закрытия"
    FactMetric.PRICE_CONTRIBUTION -> "Вклад цены"
    FactMetric.CURRENT_DRAWDOWN -> "Текущая просадка"
    FactMetric.MAX_DRAWDOWN -> "Максимальная просадка"
    FactMetric.CASH_SHARE -> "Доля денег"
    FactMetric.EVENT_DATE -> "Дата события"
    FactMetric.EVENT_AMOUNT -> "Сумма выплаты"
    FactMetric.PE_RATIO -> "P/E T-Invest"
    FactMetric.DIVIDEND_YIELD -> "Дивидендная доходность T-Invest"
    FactMetric.CONSENSUS_TARGET_PRICE -> "Целевая цена консенсуса (оценка)"
    FactMetric.CONSENSUS_TARGET_LOW -> "Нижняя цель консенсуса (оценка)"
    FactMetric.CONSENSUS_TARGET_HIGH -> "Верхняя цель консенсуса (оценка)"
    FactMetric.CONSENSUS_BUY_COUNT -> "Покупать по консенсусу (оценка)"
    FactMetric.CONSENSUS_HOLD_COUNT -> "Держать по консенсусу (оценка)"
    FactMetric.CONSENSUS_SELL_COUNT -> "Продавать по консенсусу (оценка)"
    FactMetric.CONSENSUS_RECOMMENDATION -> "Рекомендация консенсуса (код, оценка)"
    FactMetric.INDEX_CLOSE, FactMetric.KEY_RATE, FactMetric.FX, FactMetric.CURVE_YIELD -> marketLabel(fact)
    FactMetric.ACCRUED -> "Накопленный купонный доход"
    FactMetric.EFFECTIVE_DATE -> "Дата исходных данных"
    FactMetric.COMPARISON_FROM -> "Начало периода сравнения"
    FactMetric.VALUE_CHANGE -> "Изменение стоимости"
    FactMetric.NET_EXTERNAL_FLOW -> "Чистый поток переводов"
    FactMetric.FLOW_ADJUSTED_CHANGE -> "Изменение стоимости без переводов"
    FactMetric.CLOSE_FROM -> "Начальная цена закрытия"
    FactMetric.CLOSE_TO -> "Конечная цена закрытия"
    FactMetric.OUTSIDE_BAND -> "Отклонение от целевого диапазона"
    FactMetric.LIMIT_EXCESS -> "Превышение лимита"
    FactMetric.TWR_FROM -> "Начало расчёта доходности"
    FactMetric.TWR -> "Доходность с учётом времени"
    FactMetric.MCFTR_RETURN -> "Доходность индекса MCFTR"
    FactMetric.POLICY_RETURN -> "Доходность эталона портфеля"
    FactMetric.RATE_UP_1PP -> "Влияние роста ставки на 1 п. п."
    else -> fact.metric.name
}

internal fun marketLabel(fact: Fact): String = when (fact.metric) {
    FactMetric.INDEX_CLOSE -> "Индекс ${fact.dimension ?: "MOEX"}"
    FactMetric.KEY_RATE -> "Ключевая ставка"
    FactMetric.FX -> "Курс ${fact.dimension.orEmpty()}"
    FactMetric.CURVE_YIELD -> {
        val unit = if (fact.instrumentRef != null) "дн." else "г."
        "Кривая ОФЗ ${fact.dimension.orEmpty()} $unit"
    }
    else -> "${sourceLabel(fact.source)} ${fact.metric.name.lowercase()}${fact.dimension?.let { " $it" }.orEmpty()}"
}

internal fun sourceLabel(source: FactSource): String = when (source) {
    FactSource.TINVEST -> "T-Invest"
    FactSource.MOEX_ISS -> "MOEX"
    FactSource.CBR -> "ЦБ"
    FactSource.POLICY -> "политика"
    FactSource.CALC -> "расчёт"
}

internal fun boundSingleLine(value: String, maxUnits: Int): String {
    val singleLine = buildString(value.length) {
        value.forEach { character ->
            if (character == '\n' || character == '\r' || Character.getType(character) == Character.CONTROL.toInt()) append(' ')
            else append(character)
        }
    }.trim()
    if (singleLine.length <= maxUnits) return singleLine
    var end = maxUnits
    if (end > 0 && Character.isHighSurrogate(singleLine[end - 1])) end--
    return singleLine.substring(0, end) + "…"
}
