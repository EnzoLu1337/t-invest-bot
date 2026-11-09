package ru.enzolu.invest.digest.render

import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.analytics.portfolio.AllocationCalculator
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.Slice
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.BondView
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.PositionView
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Ratio

/** Extended `/portfolio`: the plan 2 account block with per-position metrics, then the spec §7.4 sections. */
class PortfolioReport(private val portfolio: PortfolioRenderer) {

    fun render(analyses: List<AccountAnalysis>, stale: Boolean): String = buildString {
        append(portfolio.title(stale, analyses.isEmpty()))
        analyses.forEach { append("\n\n").append(account(it)) }
    }

    private fun account(analysis: AccountAnalysis): String {
        if (portfolio.isEmpty(analysis.sync)) return portfolio.emptyLine(analysis.sync)
        val views = analysis.positions.associateBy { it.position.instrumentUid }
        val lines = portfolio.accountLines(analysis.sync) { position -> views[position.instrumentUid]?.let(::details) ?: "" }
        analysis.allocation?.let { allocation ->
            lines += "<b>Структура</b>"
            lines += "Классы: " + slices(allocation.byClass) { escapeHtml(Labels.assetClass(it.key)) }
            lines += "Секторы: " + slices(allocation.bySector) { escapeHtml(Labels.sector(it.key)) }
            lines += "Эмитенты: " + slices(allocation.byIssuer) {
                if (it.key == AllocationCalculator.CASH) Labels.assetClass(it.key) else escapeHtml(it.label)
            }
            // Cash is keyed by its currency code here, like the positions.
            lines += "Валюты: " + slices(allocation.byCurrency) { escapeHtml(it.key) } +
                (analysis.fxDate?.takeIf { allocation.byCurrency.size > 1 }?.let { " (курсы ЦБ на ${RuFormat.date(it)})" } ?: "")
            if (allocation.unconverted.isNotEmpty()) {
                lines += "⚠️ Без курса ЦБ, не учтены: " + tickers(analysis, allocation.unconverted)
            }
        }
        lines += returns(analysis)
        lines += income(analysis)
        if (analysis.positions.any { it.instrument?.type == InstrumentType.BOND }) lines += bonds(analysis)
        lines += cash(analysis)
        return lines.joinToString("\n")
    }

    private fun details(view: PositionView): String = buildString {
        view.position.expectedYield?.let { append(" · P&amp;L ${RuFormat.signedMoney(it)}") }
        if (view.freshness == Freshness.FRESH) view.stats?.dayChange?.let { append(" · день ${RuFormat.change(it)}") }
        view.bond?.let { append(bond(it)) }
        val lastClose = view.stats?.lastDate?.let(RuFormat::date) ?: NO_DATA
        append(
            when (view.freshness) {
                Freshness.FRESH -> ""
                Freshness.LAGGING -> " · закрытие $lastClose"
                Freshness.STALE -> " · ⚠️ закрытие $lastClose"
                Freshness.NO_DATA -> if (view.series == null) " · вне MOEX" else " · история: нет данных"
            },
        )
        view.bond?.info?.let { info ->
            if (info.hasDefault) append(" · ⚠️ дефолт")
            if (info.hasTechnicalDefault) append(" · ⚠️ технический дефолт")
        }
    }

    private fun bond(bond: BondView): String = buildString {
        when (val metrics = bond.metrics) {
            is FixedBondMetrics -> {
                val basis = if (metrics.basis == YieldBasis.OFFER) " к оферте ${RuFormat.date(metrics.horizon)}" else ""
                append(" · YTM$basis ${RuFormat.percentValue(metrics.ytm.toPercent())} · D ${RuFormat.number(metrics.modifiedYears, 2)}")
            }
            is FloaterMetrics -> append(" · флоатер, D≈${RuFormat.number(metrics.durationYears, 2)}")
            null -> append(" · YTM нет данных")
        }
        if (bond.yieldMismatch != null && bond.moexYieldPercent != null) {
            append(" · ⚠️ MOEX ${RuFormat.percentValue(bond.moexYieldPercent)}")
        }
    }

    private fun slices(slices: List<Slice>, label: (Slice) -> String): String {
        val shown = slices.take(MAX_SLICES).map { "${label(it)} ${RuFormat.percent(it.weight)}" }
        val rest = slices.drop(MAX_SLICES)
        val others = if (rest.isEmpty()) emptyList() else listOf("остальные ${RuFormat.percent(rest.map { it.weight }.reduce(Ratio::plus))}")
        return (shown + others).joinToString(" · ")
    }

    private fun returns(analysis: AccountAnalysis): List<String> {
        val returns = analysis.returns
        val twr = returns.twr
        return listOf(
            "<b>Доходность</b>",
            "XIRR с первой операции: " + (returns.xirr?.let { "${RuFormat.percent(it)} годовых" } ?: NO_DATA),
            if (twr == null) {
                "TWR: $NO_DATA (нужно два снимка или больше)"
            } else {
                "TWR с ${RuFormat.date(twr.from)}: ${RuFormat.change(twr.totalReturn)} · MCFTR " +
                    (returns.mcftr?.let { RuFormat.change(it) } ?: NO_DATA) +
                    " · просадка от пика: макс. ${RuFormat.percent(twr.maxDrawdown)}, сейчас ${RuFormat.percent(twr.currentDrawdown)}"
            },
        )
    }

    private fun income(analysis: AccountAnalysis): List<String> {
        val lines = mutableListOf(
            "<b>Доходы и расходы</b>",
            "С начала года: " + flows(analysis.incomeYear, external = false),
            "За всё время: " + flows(analysis.incomeTotal, external = true),
        )
        val otherCurrency = maxOf(analysis.incomeYear.otherCurrencyCount, analysis.incomeTotal.otherCurrencyCount)
        if (otherCurrency > 0) lines += "⚠️ Не учтены операции в другой валюте: $otherCurrency"
        val realized = analysis.realized
        // Unmatched: a securities transfer or a trade without a positive quantity (see RealizedReport).
        lines += "Реализованный результат по акциям и фондам (FIFO, без комиссий): ${RuFormat.signedMoney(realized.total)}" +
            (if (realized.unmatched.isEmpty()) "" else " · ⚠️ неполные данные о сделках: " + tickers(analysis, realized.unmatched))
        return lines
    }

    private fun flows(summary: CashFlowSummary, external: Boolean): String {
        val parts = mutableListOf<String>()
        if (external) {
            parts += "пополнения ${RuFormat.money(summary.deposits)}"
            parts += "выводы ${RuFormat.money(summary.withdrawals)}"
        }
        parts += "купоны ${RuFormat.money(summary.coupons)}"
        parts += "дивиденды ${RuFormat.money(summary.dividends)}"
        parts += "погашения ${RuFormat.money(summary.principalRepaid)}"
        parts += "комиссии ${RuFormat.money(summary.fees)}"
        parts += "налоги ${RuFormat.money(summary.taxes)}"
        if (!summary.other.isZero()) parts += "прочее ${RuFormat.money(summary.other)}"
        return parts.joinToString(" · ")
    }

    private fun bonds(analysis: AccountAnalysis): List<String> {
        val sensitivity = analysis.rateSensitivity
        val events = analysis.events.joinToString(" · ") { event ->
            "${SHORT_DATE.format(event.date)} ${Labels.event(event.kind)} ${ticker(analysis, event.instrumentUid)} " +
                (event.amount?.let { RuFormat.money(it) } ?: "сумма не объявлена")
        }
        return listOf(
            "<b>Облигации</b>",
            "При росте ставок на 1 п.п.: ${RuFormat.money(sensitivity.total)}" +
                (if (sensitivity.missing.isEmpty()) "" else " (без метрик: ${tickers(analysis, sensitivity.missing)})"),
            "Ближайшие 14 дней: " + events.ifEmpty { "событий нет" },
        )
    }

    private fun cash(analysis: AccountAnalysis): List<String> {
        val cost = analysis.cashCost
        return when {
            cost != null -> listOf(
                "<b>Деньги</b>",
                "Упущенный доход по ключевой ставке ${RuFormat.rate(cost.keyRate.percent)} (оценка): " +
                    "${RuFormat.money(cost.perMonth)} в месяц, ${RuFormat.money(cost.perYear)} в год",
            )
            analysis.sync.snapshot.cash.amount.signum() > 0 -> listOf("<b>Деньги</b>", "Упущенный доход по ключевой ставке: $NO_DATA")
            else -> emptyList()
        }
    }

    private fun ticker(analysis: AccountAnalysis, uid: InstrumentUid): String =
        escapeHtml(analysis.sync.instruments[uid]?.ticker ?: uid.value)

    private fun tickers(analysis: AccountAnalysis, uids: List<InstrumentUid>): String =
        uids.joinToString(", ") { ticker(analysis, it) }

    private companion object {
        const val NO_DATA = "нет данных"
        const val MAX_SLICES = 5
        val SHORT_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM")
    }
}
