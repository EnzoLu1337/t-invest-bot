package ru.enzolu.invest.digest.render

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.Executor
import ru.enzolu.invest.digest.analysis.ReviewTarget
import ru.enzolu.invest.domain.port.IdeaAction
import ru.enzolu.invest.domain.port.IdeaAdvisor
import ru.enzolu.invest.domain.port.IdeaCase
import ru.enzolu.invest.domain.port.IdeaRisk
import ru.enzolu.invest.domain.port.IdeaSupport
import ru.enzolu.invest.domain.port.IdeaThesis

/** One in-flight review and one cached result per owner. Only the signal list leaves this class. */
internal class IdeaTheses(private val advisor: IdeaAdvisor, private val worker: Executor, private val clock: Clock) {
    private data class Batch(val day: LocalDate, val rows: List<Pair<ReviewTarget, IdeaCase>>)
    private var cached: Pair<Batch, String>? = null
    private var running = false
    private var retry = Instant.MIN

    @Synchronized
    fun review(day: LocalDate, rows: List<Pair<ReviewTarget, IdeaCase>>): String {
        if (rows.isEmpty()) return "Нет кандидатов со статусом «Наблюдать». Причины в /ideas."
        val batch = Batch(day, rows)
        cached?.let { if (it.first == batch) return it.second }
        if (running) return PENDING
        if (clock.instant() < retry) return FAILED
        running = true
        try {
            worker.execute {
                val report = try {
                    val result = advisor.review(rows.map { it.second })
                    result?.let { render(rows, it) }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    null
                } catch (_: Exception) {
                    null
                }
                synchronized(this) {
                    if (report != null) cached = batch to report
                    else retry = clock.instant().plusSeconds(3600)
                    running = false
                }
            }
        } catch (_: Exception) {
            running = false
            retry = clock.instant().plusSeconds(3600)
            return FAILED
        }
        return PENDING
    }

    private fun render(rows: List<Pair<ReviewTarget, IdeaCase>>, results: List<IdeaThesis>): String {
        val indexed = rows.mapIndexed { i, row -> "I${i + 1}" to row }.toMap()
        require(results.size == rows.size && results.map { it.ref }.toSet() == indexed.keys)
        return buildString {
            append("<b>Тезисы ИИ · приоритет изучения</b>\nТолько для наблюдения. Покупки не оценивались.")
            for (result in results) {
                val (item, allowed) = indexed.getValue(result.ref)
                require(result.support in allowed.supports && result.risk in allowed.risks)
                val action = when (result.action) {
                    IdeaAction.WATCH -> "Наблюдать"
                    IdeaAction.DEFER -> "Отложить"
                }
                append("\n\n${safeText(item.ticker)} · $action\n${result.support.text()}")
                val (risk, check) = result.risk.detail()
                append("\nРиск · $risk\nПроверить · $check")
            }
            append("\n\nИсходные данные и даты · /ideas")
        }
    }

    private companion object {
        const val PENDING = "Запущен анализ ИИ. Откройте /ideas ai повторно через пару минут."
        const val FAILED = "Не удалось получить проверенные тезисы. Повтор возможен через час. Локальный разбор в /ideas."
    }
}

private fun IdeaSupport.text() = when (this) {
    IdeaSupport.PE_DISCOUNT -> "При отборе P/E был ниже медианы сектора."
    IdeaSupport.TTM_PROFIT -> "За последние 12 месяцев компания получила прибыль."
    IdeaSupport.POSITIVE_FCF -> "За 12 месяцев свободный денежный поток положительный."
    IdeaSupport.PROFIT_GROWTH -> "В отчёте компании прибыль выросла год к году."
    IdeaSupport.YIELD_PREMIUM -> "При отборе доходность превышала кривую ОФЗ при той же дюрации."
    IdeaSupport.DURATION_FITS -> "Дюрация укладывается в горизонт политики."
    IdeaSupport.LIQUIDITY -> "Средний оборот фонда проходит порог политики."
    IdeaSupport.LOW_FEE -> "Фиксированная комиссия ниже медианы по фондам."
}

private fun IdeaRisk.detail() = when (this) {
    IdeaRisk.EARNINGS_CYCLE -> "прибыль может быть на пике цикла" to "устойчивость прибыли за несколько лет"
    IdeaRisk.NO_ISSUER_REPORT -> "нет свежей сверки с отчётом компании" to "последнюю отчётность эмитента"
    IdeaRisk.PROFIT_DECLINE -> "прибыль в отчёте снизилась год к году" to "причины снижения и разовые расходы"
    IdeaRisk.DRAWDOWN -> "цена заметно снизилась от максимума" to "причины снижения за 250 сессий"
    IdeaRisk.RATE_CHANGE -> "при росте ставок цена может упасть" to "изменение цены при росте ставок"
    IdeaRisk.CREDIT -> "эмитент может не исполнить обязательства" to "рейтинг выпуска и долговую нагрузку"
    IdeaRisk.REINVESTMENT -> "будущие ставки могут снизиться" to "условия повторного вложения выплат"
    IdeaRisk.TRACKING -> "доходность фонда может отстать от ориентира" to "отклонение от ориентира за год"
    IdeaRisk.TOTAL_COST -> "фиксированная комиссия не учитывает все расходы" to "полные расходы фонда и спред"
}
