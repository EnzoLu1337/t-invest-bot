package ru.enzolu.invest.digest.render

import java.time.LocalDate
import ru.enzolu.invest.analytics.portfolio.FinancialPeriod
import ru.enzolu.invest.analytics.portfolio.MovementGap
import ru.enzolu.invest.analytics.portfolio.ResultGap
import ru.enzolu.invest.analytics.portfolio.VerifiedInterval
import ru.enzolu.invest.digest.analysis.IncomeAccount
import ru.enzolu.invest.domain.time.moscowDate

/** Owner-facing evidence. Never pass an operation, account ID, UID or raw type into the client. */
data class IncomeGap(
    val date: LocalDate,
    val instrument: String?,
    val measure: String,
    val reason: String,
    val action: String,
    val through: LocalDate? = null,
)

data class IncomeCoverage(
    val end: LocalDate?,
    val period: FinancialPeriod?,
    val warning: String?,
    val gaps: List<IncomeGap>,
    val suggested: VerifiedInterval?,
) {
    val complete: Boolean get() = warning == null && period?.complete == true
}

fun IncomeAccount.coverage(from: LocalDate, through: LocalDate, suggest: Boolean = false): IncomeCoverage {
    val end = takenAt?.moscowDate()?.let { minOf(it, through) }
    val period = end?.takeIf { it >= from }?.let { history?.period(from, it) }
    val unavailable = when {
        end == null -> "нет снимка портфеля"
        end < from -> "снимок раньше начала периода"
        end < through -> "снимок устарел, учтено по ${RuFormat.date(end)}"
        period == null -> "история недоступна"
        else -> null
    }
    val warning = listOfNotNull(unavailable, period?.incomeWarning()).joinToString(" · ").ifEmpty { null }
    val gaps = buildList {
        if (unavailable != null) {
            add(IncomeGap(through, null, "Итог за выбранный период", unavailable, "Обновите портфель"))
        }
        if (period != null && !period.complete) addAll(periodGaps(period, from, requireNotNull(end)))
    }
    val suggested = if (suggest && warning != null && period != null)
        history?.latestVerifiedInterval(from, requireNotNull(end)) else null
    return IncomeCoverage(end, period, warning, gaps.distinct(), suggested)
}

private fun IncomeAccount.periodGaps(period: FinancialPeriod, from: LocalDate, end: LocalDate) = buildList {
    val opening = from.minusDays(1)
    val choose = "Выберите период с проверенными снимками"
    if (period.reconciliationMismatch) {
        add(IncomeGap(end, null, "Итог по операциям", "результат по снимкам расходится с операциями",
            "Сверьте операции и остатки с брокерским отчётом"))
    }
    period.gap?.takeUnless { it == ResultGap.MOVEMENT }?.let { gap ->
        val date = when (gap) {
            ResultGap.HISTORY -> opening
            ResultGap.OPERATIONS, ResultGap.SNAPSHOT -> takenAt?.moscowDate() ?: end
            else -> end
        }
        add(IncomeGap(date, null, "Итог по операциям", gap.explain(), gap.action()))
    }
    if (period.snapshotResult == null) {
        if (!period.verifiedOpening) add(IncomeGap(opening, null, "Результат по снимкам",
            "нет проверенного начального снимка", choose))
        if (!period.verifiedClosing) add(IncomeGap(end, null, "Результат по снимкам",
            "нет проверенного конечного снимка", choose))
    }
    for (item in period.unresolved) {
        add(IncomeGap(item.from, instruments[item.uid]?.ticker, "Итог по операциям · ${item.currency.code}",
            "${item.label()} · ${item.count}", ResultGap.MOVEMENT.action(), item.through.takeIf { it != item.from }))
    }
    for (row in period.securities) {
        val gap = row.gap ?: continue
        if (gap == period.gap || period.unresolved.any { it.uid == row.uid }) continue
        val ticker = instruments[row.uid]?.ticker
        when (gap) {
            ResultGap.QUOTE, ResultGap.QUOTE_MISSING, ResultGap.QUOTE_STALE -> {
                if (row.opening == null) add(IncomeGap(opening, ticker, "Переоценка на начало", gap.explain(), gap.action()))
                if (row.closing == null) add(IncomeGap(end, ticker, "Переоценка на конец", gap.explain(), gap.action()))
            }
            else -> add(IncomeGap(from, ticker, "Результат по бумаге", gap.explain(), gap.action(), end.takeIf { it != from }))
        }
    }
}

internal fun MovementGap.label(): String = when (category) {
    "OPTION_EXPIRATION" -> "Экспирация опционов без подтверждённой стоимости открытия"
    "UNIDENTIFIED_TRADE" -> "Сделки без идентификатора бумаги"
    "UNIDENTIFIED_PRINCIPAL" -> "Погашения без идентификатора бумаги"
    else -> "Операции неизвестного типа"
}

private fun ResultGap.action() = when (this) {
    ResultGap.OPERATIONS, ResultGap.SNAPSHOT, ResultGap.INSTRUMENT -> "Обновите портфель"
    ResultGap.CASH_MISMATCH -> "Сверьте остатки и операции с брокерским отчётом"
    ResultGap.MOVEMENT -> "Сверьте тип и сумму операции с брокерским отчётом"
    ResultGap.QUOTE, ResultGap.QUOTE_MISSING, ResultGap.QUOTE_STALE -> "Обновите рыночные данные или выберите даты со снимками"
    ResultGap.HISTORY -> "Проверьте историю сделок и выберите период с подтверждёнными остатками"
    ResultGap.CURRENCY -> "Проверьте валюты операций и оценок"
    ResultGap.ACTIONS -> "Проверьте данные о преобразованиях бумаг"
}
