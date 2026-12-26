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
    LlmTask.REVIEW -> "Ревью"
    LlmTask.IDEAS -> "Идеи"
    LlmTask.SEARCH -> "Поиск ставки"
    LlmTask.EXTRACTION -> "Решение ЦБ"
}

data class CostSummary(
    val knownUsd: BigDecimal?,
    val unpriced: Int,
    val pending: Int,
    val succeeded: Int,
    val failed: Int,
    val estimated: Int,
    val reviews: Int,
)

fun summarizeCost(calls: List<LlmCall>): CostSummary {
    val finished = calls.mapNotNull { it.usage }
    return CostSummary(
        knownUsd = finished.mapNotNull { it.costUsd }.reduceOrNull(BigDecimal::add),
        unpriced = finished.count { it.costUsd == null },
        pending = calls.size - finished.size,
        succeeded = finished.count { it.successful },
        failed = finished.count { !it.successful },
        estimated = finished.count { it.costUsd != null && it.estimated },
        reviews = calls.count { it.task == LlmTask.REVIEW },
    )
}

private fun CostSummary.cost(): String = buildString {
    append(knownUsd?.let { "${it.localAmount()} USD" } ?: "Стоимость неизвестна")
    if (estimated > 0) append(" · по тарифу · $estimated")
    if (unpriced > 0) append(" · Без цены · $unpriced")
}

private fun BigDecimal.localAmount(): String = stripTrailingZeros().toPlainString().replace('.', ',')

fun costReport(day: LocalDate, limit: Int, calls: List<LlmCall>, provider: ProviderBudget? = null) = buildString {
    append("<b>Запросы ИИ · ${RuFormat.date(day)} МСК</b>")
    append("\nИспользовано ${calls.size} из $limit")
    if (calls.size >= limit) append("\nСуточный лимит исчерпан. Обновится в 00:00 МСК.")
    else if (calls.size * 5L >= limit * 4L) append("\nОсталось запросов · ${limit - calls.size}")
    val total = summarizeCost(calls)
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
        val local = total.knownUsd
        if (used != null && local != null) {
            append("\nСверка провайдера · ${used.stripTrailingZeros().toPlainString()} USD · локально учтено " +
                "${local.localAmount()} USD · разница ${(used - local).localAmount()} USD")
        }
    }
    if (calls.isEmpty()) {
        append("\nСегодня запросов не зарегистрировано.")
        return@buildString
    }
    append("\nИзвестная стоимость · ${total.cost()}")
    append("\nОшибки · ${total.failed}")
    append(" · Без результата · ${total.pending}")
    val groups = calls.groupBy { it.task to it.model }
    for ((key, group) in groups) {
        if (length > 2700) {
            append("\nЧасть групп скрыта. В итоге учтены все запросы.")
            break
        }
        append("\n\n<b>${key.first.label()}")
        key.second?.let { append(" · ${safeText(it)}") }
        append(" · ${group.size}</b>\n${summarizeCost(group).cost()}")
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
