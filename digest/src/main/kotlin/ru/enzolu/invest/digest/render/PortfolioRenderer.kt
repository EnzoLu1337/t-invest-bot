package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.consistency.ConsistencyProblem
import ru.enzolu.invest.analytics.consistency.TotalMismatch
import ru.enzolu.invest.analytics.consistency.UnresolvedInstrument
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW

/** `/portfolio` text in Telegram HTML. Every tag stays within one line (the message splitter cuts at line breaks). */
class PortfolioRenderer {

    fun render(syncs: List<AccountSync>, stale: Boolean): String = buildString {
        append("<b>Портфель</b>")
        if (stale) append("\nT-Invest недоступен — показан последний сохранённый снимок.")
        if (syncs.isEmpty()) append("\nСчетов нет.")
        syncs.forEach { append("\n\n").append(account(it)) }
    }

    private fun account(sync: AccountSync): String {
        val snapshot = sync.snapshot
        val total = snapshot.totalValue
        val lines = mutableListOf(
            "<b>${escapeHtml(sync.account.name)}</b> · ${TIME.format(snapshot.takenAt)} МСК",
            "Всего: ${RuFormat.money(total)} · деньги: ${RuFormat.money(snapshot.cash)}",
        )
        val (inBase, foreign) = snapshot.positions.partition { it.marketValue.currency == total.currency }
        (inBase.sortedByDescending { value(it).amount } + foreign)
            .forEach { lines += position(it, sync.instruments[it.instrumentUid], total) }
        sync.consistency.problems.forEach { lines += problem(it) }
        if (!sync.consistency.totalChecked) lines += "Итог не сверен: есть позиции в валюте, нужны курсы ЦБ."
        return lines.joinToString("\n")
    }

    private fun position(position: Position, instrument: Instrument?, total: Money): String {
        val label = instrument?.let { "${escapeHtml(it.ticker)} ${escapeHtml(it.name)}" }
            ?: escapeHtml(position.instrumentUid.value)
        val accrued = position.accruedInterest?.let { " + НКД ${RuFormat.money(it)}" } ?: ""
        val weight = if (position.marketValue.currency == total.currency && !total.isZero()) {
            " · ${RuFormat.percent(Ratio.of(value(position), total))}"
        } else {
            ""
        }
        return "• $label — ${RuFormat.quantity(position.quantity)} шт · ${RuFormat.money(position.marketValue)}$accrued$weight"
    }

    private fun problem(problem: ConsistencyProblem): String = when (problem) {
        is UnresolvedInstrument -> "⚠️ Инструмент не найден в справочнике T-Invest: ${escapeHtml(problem.uid.value)}."
        is TotalMismatch -> "⚠️ Сумма позиций и денег ${RuFormat.money(problem.computed)} расходится " +
            "с итогом брокера ${RuFormat.money(problem.reported)} на ${RuFormat.percent(problem.deviation)}."
    }

    private fun value(position: Position): Money =
        position.accruedInterest?.let { position.marketValue + it } ?: position.marketValue

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}
