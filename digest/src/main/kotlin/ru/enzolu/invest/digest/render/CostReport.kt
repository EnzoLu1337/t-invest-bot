package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.port.LlmCall
import ru.enzolu.invest.domain.port.LlmTask
import ru.enzolu.invest.domain.port.LlmUsage
import ru.enzolu.invest.domain.port.ProviderBudget

private fun LlmTask.label() = when (this) {
    LlmTask.ASSISTANT -> "Вопросы"
    LlmTask.DEEP -> "Подробный разбор"
    LlmTask.DIGEST -> "Сводка"
    LlmTask.IDEAS -> "Идеи"
    LlmTask.SEARCH -> "Поиск ставки"
    LlmTask.EXTRACTION -> "Решение ЦБ"
}

private fun List<LlmCall>.cost(): String {
    val prices = mapNotNull { it.usage?.costUsd }
    if (prices.isEmpty()) return "Стоимость неизвестна"
    val amount = prices.sumOf { it }.stripTrailingZeros().toPlainString().replace('.', ',')
    val estimates = count { it.usage?.estimated == true }
    return buildString {
        append("$amount USD")
        if (estimates > 0) append(" · по тарифу · $estimates")
        if (prices.size < size) append(" · Без цены · ${size - prices.size}")
    }
}

private fun List<LlmCall>.knownCostUsd(): BigDecimal? = mapNotNull { it.usage?.costUsd }
    .takeIf { it.isNotEmpty() }?.sumOf { it }

private fun BigDecimal.localAmount(): String = stripTrailingZeros().toPlainString().replace('.', ',')

fun costReport(day: LocalDate, limit: Int, calls: List<LlmCall>, provider: ProviderBudget? = null) = buildString {
    append("<b>Запросы ИИ · ${RuFormat.date(day)} МСК</b>")
    append("\nИспользовано ${calls.size} из $limit")
    if (calls.size >= limit) append("\nСуточный лимит исчерпан. Обновится в 00:00 МСК.")
    else if (calls.size * 5L >= limit * 4L) append("\nОсталось запросов · ${limit - calls.size}")
    provider?.let { budget ->
        budget.rejection?.let { append("\nПровайдер отклонил запросы · ${safeText(it)}") }
        val used = budget.usedUsd
        val providerLimit = budget.limitUsd
        if (used != null && providerLimit != null && providerLimit.signum() > 0) {
            val threshold = budget.warningThreshold ?: "0.8".toBigDecimal()
            if (used >= providerLimit * threshold) {
                append("\nБюджет провайдера почти исчерпан · ${used.stripTrailingZeros().toPlainString()} / " +
                    "${providerLimit.stripTrailingZeros().toPlainString()} USD")
            }
        }
        val local = calls.knownCostUsd()
        if (used != null && local != null) {
            append("\nСверка провайдера · ${used.stripTrailingZeros().toPlainString()} USD · локально учтено " +
                "${local.localAmount()} USD · разница ${(used - local).localAmount()} USD")
        }
    }
    if (calls.isEmpty()) {
        append("\nСегодня запросов не зарегистрировано.")
        return@buildString
    }
    append("\nИзвестная стоимость · ${calls.cost()}")
    append("\nОшибки · ${calls.count { it.usage?.successful == false }}")
    append(" · Без результата · ${calls.count { it.usage == null }}")
    val groups = calls.groupBy { it.task to it.model }
    for ((key, group) in groups) {
        if (length > 2700) {
            append("\nЧасть групп скрыта. В итоге учтены все запросы.")
            break
        }
        append("\n\n<b>${key.first.label()}")
        key.second?.let { append(" · ${safeText(it)}") }
        append(" · ${group.size}</b>\n${group.cost()}")
        fun tokens(read: (LlmUsage) -> Int?): String {
            val values = group.mapNotNull { it.usage?.let(read) }
            if (values.isEmpty()) return "нет данных"
            return values.sumOf { it.toLong() }.toString() + if (values.size == group.size) "" else " (частично)"
        }
        if (key.first != LlmTask.SEARCH) {
            append("\nТокены · вход ${tokens { it.input }} · выход ${tokens { it.output }} · кэш ${tokens { it.cached }}")
        }
    }
    append("\n\nЦены маршрутизатора могут отражать экономию по подписке. Фактическое списание не проверялось.")
}
