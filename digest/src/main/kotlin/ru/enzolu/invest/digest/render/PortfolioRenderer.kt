package ru.enzolu.invest.digest.render

import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.consistency.ConsistencyProblem
import ru.enzolu.invest.analytics.consistency.TotalMismatch
import ru.enzolu.invest.analytics.consistency.UnresolvedInstrument
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW

internal fun PortfolioSnapshot.noPositionsLabel(): String? {
    if (positions.isNotEmpty() || !cash.isZero() || !totalValue.isZero()) return null
    return if (cashObserved && totalValueObserved) "счёт пуст" else "позиций нет · остатки неизвестны"
}

/** `/portfolio` text in Telegram HTML. Every tag stays within one line (the message splitter cuts at line breaks). */
class PortfolioRenderer {

    fun render(syncs: List<AccountSync>, stale: Boolean): String = buildString {
        append(title(stale, syncs.isEmpty()))
        syncs.forEach { append("\n\n").append(compactLine(it) ?: accountLines(it) { "" }.joinToString("\n")) }
    }

    internal fun title(stale: Boolean, empty: Boolean): String = buildString {
        append("<b>Портфель</b>")
        if (stale) append("\nT-Invest недоступен — показан последний сохранённый снимок.")
        if (empty) append("\nСчетов нет.")
    }

    internal fun compactLine(sync: AccountSync): String? = sync.snapshot.noPositionsLabel()?.let { label ->
        "<b>${escapeHtml(sync.account.name)}</b> · $label"
    }

    /** Account header, position lines with [suffix] appended, and consistency warnings. */
    internal fun accountLines(sync: AccountSync, suffix: (Position) -> String): MutableList<String> {
        val snapshot = sync.snapshot
        val total = snapshot.totalValue
        val lines = mutableListOf(
            "<b>${escapeHtml(sync.account.name)}</b> · ${TIME.format(snapshot.takenAt)} МСК",
            "Всего: ${snapshot.observedTotalValue?.let(RuFormat::money) ?: "нет данных"} · " +
                "деньги: ${snapshot.observedCash?.let(RuFormat::money) ?: "нет данных"}",
        )
        val (inBase, foreign) = snapshot.positions.partition { it.marketValue.currency == total.currency }
        // A position whose accrued interest is in another currency is ordered by its market value alone.
        (inBase.sortedByDescending { (dirtyValue(it) ?: it.marketValue).amount } + foreign)
            .forEach { lines += position(it, sync.instruments[it.instrumentUid], total, sync.account.brokerType) + suffix(it) }
        if (sync.account.brokerType != BrokerAccountType.DFA) {
            sync.consistency.problems.forEach { lines += problem(it) }
            if (!sync.consistency.totalChecked) lines += "Итог не сверен: есть позиции в валюте, нужны курсы ЦБ."
        }
        return lines
    }

    private fun position(position: Position, instrument: Instrument?, total: Money, brokerType: BrokerAccountType): String {
        val label = when {
            instrument != null -> "${escapeHtml(instrument.ticker)} ${escapeHtml(instrument.name)}"
            brokerType == BrokerAccountType.DFA -> "ЦФА"
            else -> escapeHtml(position.instrumentUid.value)
        }
        val accrued = position.accruedInterest?.let { " + НКД ${RuFormat.money(it)}" } ?: ""
        val value = dirtyValue(position)
        val weight = if (value != null && value.currency == total.currency && !total.isZero()) {
            " · ${RuFormat.percent(Ratio.of(value, total))}"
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

    /**
     * Market value plus accrued interest; null when they are in different currencies: without FX rates their sum, and
     * so the position's weight, is not computable here.
     */
    private fun dirtyValue(position: Position): Money? {
        val accrued = position.accruedInterest ?: return position.marketValue
        return if (accrued.currency == position.marketValue.currency) position.marketValue + accrued else null
    }

    private companion object {
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}
