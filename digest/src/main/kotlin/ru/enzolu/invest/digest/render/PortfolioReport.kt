package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import ru.enzolu.invest.domain.money.sum
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.analytics.profile.FinancialIssuer
import ru.enzolu.invest.analytics.profile.FinancialIssuers
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.policy.FactorTag
import ru.enzolu.invest.domain.policy.PolicyStatus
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

    fun compact(analyses: List<AccountAnalysis>, stale: Boolean): String = buildList {
        add(portfolio.title(stale, analyses.isEmpty()))
        if (analyses.isEmpty()) return@buildList
        val included = analyses.map { it.sync }.filter {
            it.account.kind == AccountKind.REAL && it.account.brokerType != BrokerAccountType.DFA
        }
        if (included.size > 1 && !stale) {
            val snapshots = included.map { it.snapshot }
            val totals = snapshots.mapNotNull { it.observedTotalValue }
            val currency = totals.map { it.currency }.distinct().singleOrNull()
            val comparable = snapshots.map { it.tradingDate }.distinct().size == 1 &&
                snapshots.map { it.accountId }.distinct().size == snapshots.size && included.all { it.consistency.ok }
            if (comparable && currency != null && totals.size == snapshots.size) {
                add("<b>Всего по счетам: ${RuFormat.money(totals.sum(currency))}</b>")
                val cash = snapshots.mapNotNull { it.observedCash }
                if (cash.size == snapshots.size && cash.all { it.currency == currency })
                    add("Деньги: ${RuFormat.money(cash.sum(currency))}")
            } else add("Общий итог недоступен. Проверьте даты, валюты и полноту снимков.")
            if (included.size != analyses.size) add("Учтены реальные счета без ЦФА.")
        }
        val stamp = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
        for (analysis in analyses) {
            val sync = analysis.sync
            val snapshot = sync.snapshot
            add("")
            val empty = portfolio.compactLine(sync)
            if (empty != null) {
                add(empty)
                continue
            }
            add("<b>${escapeHtml(sync.account.name)}</b> · ${stamp.format(snapshot.takenAt)} МСК")
            add("Всего: ${snapshot.observedTotalValue?.let(RuFormat::money) ?: NO_DATA} · деньги: " +
                (snapshot.observedCash?.let(RuFormat::money) ?: NO_DATA))
            if (!sync.consistency.ok) add("⚠️ Снимок не прошёл сверку")
            analysis.returns.twr?.let {
                add("TWR ${RuFormat.date(it.from)} – ${RuFormat.date(it.to)} · ${RuFormat.performance(it.totalReturn)}")
            }
            analysis.comparison?.let { comparison ->
                comparison.profit?.let { add("Результат за период без переводов: ${RuFormat.signedMoney(it)}") }
                if (comparison.recovered) add("⚠️ История частично восстановлена")
                if (comparison.links.any { link -> link.transfers.any { it.ts < link.end.takenAt && !it.amount.isZero() } })
                    add("TWR приблизительный, переводы учтены на конец интервала")
            }
            analysis.events.minByOrNull { it.date }?.let { event ->
                val estimate = event.amount?.let { " · оценка ${RuFormat.money(it)}" }.orEmpty()
                val code = sync.instruments[event.instrumentUid]?.ticker?.let { " " + escapeHtml(it) }.orEmpty()
                add("По графику ${RuFormat.date(event.date)} · ${Labels.event(event.kind)}$code$estimate")
            }
            analysis.policy?.let { view ->
                val loaded = view.load as? PolicyLoad.Loaded
                when {
                    loaded == null -> add("⚠️ Политика недоступна")
                    view.overridesErrors.isNotEmpty() || view.unvalued.isNotEmpty() || !view.cashValued ||
                        !snapshot.cashObserved || !snapshot.totalValueObserved || !sync.consistency.ok ->
                        add("⚠️ Неполная проверка политики")
                    view.deviations.isNotEmpty() -> {
                        val label = if (loaded.policy.status == PolicyStatus.DRAFT) "Черновик политики" else "Политика"
                        add("$label · отклонений: ${view.deviations.distinct().size}")
                    }
                }
            }
        }
        add("\nПодробности по бумагам и рискам: /portfolio full")
    }.joinToString("\n")

    fun render(analyses: List<AccountAnalysis>, stale: Boolean): String = buildString {
        append(portfolio.title(stale, analyses.isEmpty()))
        analyses.forEach { append("\n\n").append(account(it)) }
    }

    private fun account(analysis: AccountAnalysis): String {
        portfolio.compactLine(analysis.sync)?.let { label ->
            return buildList {
                add(label)
                if (analysis.returns.unpricedExternalFlow) add(xirrLine(analysis))
                if (analysis.returns.twr != null) addAll(performanceLines(analysis))
                val realized = analysis.realized
                if (analysis.sync.snapshot.totalValueObserved && analysis.sync.snapshot.cashObserved &&
                    (realized.byInstrument.isNotEmpty() || realized.partial && !realized.unavailable)) {
                    addAll(realizedLines(analysis))
                }
            }.joinToString("\n")
        }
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
        lines += policy(analysis)
        lines += registryRatingLines(analysis.registryRatings.values, analysis.analyzedAt)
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

    private fun returns(analysis: AccountAnalysis): List<String> = listOf(
        "<b>Доходность</b>",
        xirrLine(analysis),
    ) + performanceLines(analysis)

    private fun xirrLine(analysis: AccountAnalysis) =
        "XIRR с первой операции: " + when {
            analysis.returns.unpricedExternalFlow -> "нет подтверждённого эквивалента перевода в валюте счёта"
            else -> analysis.returns.xirr?.let { "${RuFormat.percent(it)} годовых" } ?: NO_DATA
        }

    private fun income(analysis: AccountAnalysis): List<String> {
        val lines = mutableListOf(
            "<b>Доходы и расходы</b>",
            "С начала года: " + flows(analysis.incomeYear, external = false),
            "За всё время: " + flows(analysis.incomeTotal, external = true),
        )
        val otherCurrency = maxOf(analysis.incomeYear.otherCurrencyCount, analysis.incomeTotal.otherCurrencyCount)
        if (otherCurrency > 0) lines += "⚠️ Не учтены операции в другой валюте: $otherCurrency"
        lines += realizedLines(analysis)
        return lines
    }

    private fun realizedLines(analysis: AccountAnalysis): List<String> {
        val lines = mutableListOf<String>()
        val realized = analysis.realized
        val result = when {
            realized.unavailable || realized.partial && realized.byInstrument.isEmpty() -> NO_DATA
            realized.partial -> "частичный итог ${RuFormat.signedMoney(realized.total)}"
            else -> RuFormat.signedMoney(realized.total)
        }
        lines += "Реализованный результат по акциям и фондам (FIFO, без комиссий): $result"
        if (realized.unavailable) {
            lines += if (!analysis.sync.snapshot.operationsSynced) "⚠️ Синхронизация операций не подтверждена."
                else "⚠️ Не удалось проверить файл преобразований инструментов."
            return lines
        }
        if (realized.appliedActions > 0) lines += "Учтено преобразований: ${realized.appliedActions}."
        if (realized.partial) {
            val labels = realized.unmatched.mapNotNull { analysis.sync.instruments[it]?.ticker?.let(::escapeHtml) }
            val unknown = realized.unmatched.size - labels.size
            val issues = buildList {
                if (labels.isNotEmpty()) add(labels.joinToString(limit = 6))
                if (unknown > 0) add("$unknown без названия")
                if (realized.missingUidCount > 0) add("операций без идентификатора: ${realized.missingUidCount}")
                if (realized.candidates.isNotEmpty()) add("возможная смена UID, нужна проверка")
            }
            lines += "⚠️ Не удалось сверить историю: ${issues.joinToString("; ")}."
        }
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

    private fun policy(analysis: AccountAnalysis): List<String> {
        val view = analysis.policy ?: return emptyList()
        val loaded = view.load as? PolicyLoad.Loaded
        if (loaded == null) {
            val errors = when (val load = view.load) {
                is PolicyLoad.Missing -> listOf("файл не найден: ${load.path}")
                is PolicyLoad.Invalid -> load.errors
                is PolicyLoad.Loaded -> error("unreachable")
            }
            return listOf("⚠️ Политика не загружена: ${escapeHtml(errors.joinToString("; "))}")
        }

        val policy = loaded.policy
        val lines = mutableListOf("<b>Политика</b> · ${if (policy.status == PolicyStatus.DRAFT) "черновик" else "утверждена"}")
        val snapshot = analysis.sync.snapshot
        val allocation = analysis.allocation
        val complete = allocation != null && allocation.unconverted.isEmpty() &&
            allocation.byClass.none { it.key == AllocationCalculator.UNKNOWN } &&
            view.cashValued && view.unvalued.isEmpty() && snapshot.cashObserved && snapshot.totalValueObserved &&
            snapshot.positions.all { it.currentPrice != null } && analysis.sync.consistency.ok
        val actual = buildMap<AssetClass, Ratio> {
            allocation?.byClass.orEmpty().forEach { slice ->
                val assetClass = when (slice.key) {
                    "SHARE" -> AssetClass.SHARES
                    "BOND" -> AssetClass.BONDS
                    "ETF" -> AssetClass.FUNDS
                    AllocationCalculator.CASH, "CURRENCY" -> AssetClass.CASH
                    else -> null
                }
                assetClass?.let { put(it, get(it)?.plus(slice.weight) ?: slice.weight) }
            }
        }
        lines += "Классы: " + listOf(AssetClass.SHARES, AssetClass.BONDS, AssetClass.FUNDS, AssetClass.CASH).joinToString(" · ") { assetClass ->
            val label = Labels.policyAssetClass(assetClass)
            val band = policy.strategic.allocation.getValue(assetClass)
            val share = actual[assetClass] ?: Ratio.ZERO.takeIf { complete }
            if (share == null) {
                "$label нет данных (цель ${RuFormat.number(band.target.toPercent(), 0)} % ± ${RuFormat.number(band.band.toPercent(), 0)})"
            } else buildString {
                append("$label ${RuFormat.percent(share)} (цель ${RuFormat.number(band.target.toPercent(), 0)} % ± ${RuFormat.number(band.band.toPercent(), 0)})")
                if (share < Ratio(band.target.value - band.band.value) || share > Ratio(band.target.value + band.band.value)) append(" ⚠️")
            }
        }
        if (view.factorExposure.isNotEmpty()) {
            lines += "Факторы: " + FactorTag.entries.filter { it in view.factorExposure }.joinToString(" · ") { tag ->
                "${Labels.factor(tag)} ${RuFormat.percent(view.factorExposure.getValue(tag))}"
            }
        }
        view.state?.let { state ->
            val groups = FinancialIssuers.exposures(state, complete)
            if (groups.isNotEmpty()) {
                lines += "<b>Финансовые эмитенты</b> · " +
                    if (groups.first().weight != null) "доля счёта без раскрытия фондов" else "неполная оценка, доли недоступны"
                for (group in groups) {
                    val label = when (group.kind) {
                        FinancialIssuer.BANK -> "Банки"
                        FinancialIssuer.EXCHANGE -> "Биржи"
                        FinancialIssuer.INSURANCE -> "Страхование"
                        FinancialIssuer.LEASING -> "Лизинг"
                        FinancialIssuer.HOLDING -> "Холдинги"
                        FinancialIssuer.UNKNOWN -> "Тип не установлен"
                    }
                    val share = group.weight?.let { " " + RuFormat.percent(it) }.orEmpty()
                    val members = group.members.take(MAX_SLICES).joinToString { uid ->
                        escapeHtml(analysis.sync.instruments[uid]?.ticker ?: "нет тикера")
                    }
                    val more = (group.members.size - MAX_SLICES).takeIf { it > 0 }?.let { " и ещё $it" }.orEmpty()
                    lines += "$label$share · $members$more"
                }
            }
        }
        val text = PolicyDeviationText(analysis)
        view.deviations.distinct().forEach { lines += text.render(it) }
        if (loaded.policy.status == PolicyStatus.DRAFT && view.deviations.isNotEmpty()) {
            lines += "⚠️ Проверки рассчитаны по черновику и не означают согласование политики"
        }
        if (view.overridesErrors.isNotEmpty()) {
            lines += "⚠️ Переопределения профиля: ${escapeHtml(view.overridesErrors.joinToString("; "))}"
        }
        if (view.unvalued.isNotEmpty()) {
            lines += "⚠️ Не учтены в проверках политики: " + view.unvalued.joinToString(", ", transform = text::instrumentLabel)
        }
        view.commission?.let { stats ->
            val target = policy.limits.commissionRate
            val actualRate = stats.rate
            val differsByMoreThanTenPercent = if (target.value.signum() == 0) {
                actualRate.value.signum() != 0
            } else {
                actualRate.value.subtract(target.value).abs().divide(target.value, java.math.MathContext.DECIMAL128) > BigDecimal("0.10")
            }
            lines += "Комиссия за ${stats.days} дней: ${RuFormat.number(actualRate.toPercent(), 3)} % от оборота " +
                "(в политике ${RuFormat.number(target.toPercent(), 2)} %)" +
                if (differsByMoreThanTenPercent) " · ⚠️ отличается от политики более чем на 10 %" else ""
        }
        return lines
    }

    private fun nbMoney(value: BigDecimal): String = RuFormat.number(value, 0)
}
