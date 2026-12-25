package ru.enzolu.invest.digest.render

import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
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
        FactUnit.RUB_PER_UNIT -> "${RuFormat.number(value.amount, 4)} ₽ за ${value.currency}"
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
