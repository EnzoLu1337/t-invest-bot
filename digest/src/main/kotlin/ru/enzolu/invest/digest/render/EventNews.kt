package ru.enzolu.invest.digest.render

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.DividendChange
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.FundamentalChange
import ru.enzolu.invest.digest.analysis.MarketChange
import ru.enzolu.invest.digest.analysis.CommodityChange
import ru.enzolu.invest.digest.analysis.RegistryChange
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.ScheduledReport
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.DividendIssuer
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.ListedStatement
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.port.StatementKind
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.time.moscowDate

private fun ResearchEvent.description(): String {
    val name = safeText(ticker)
    return when (val fact = evidence) {
        is MarketChange -> if (topic == Topic.KEY_RATE) {
            "Ключевая ставка ЦБ · ${RuFormat.rate(fact.saved.previous)} → ${RuFormat.rate(fact.saved.current)}"
        } else (when (topic) {
            Topic.USD -> "USD/RUB ЦБ"
            Topic.EUR -> "EUR/RUB ЦБ"
            Topic.CNY -> "CNY/RUB ЦБ"
            else -> name
        }) + " · " + RuFormat.performance(fact.change)
        is CommodityChange -> "${safeText(ticker)} · ${RuFormat.performance(Ratio(fact.change))}"
        is DividendChange -> if (fact.cancelled) "$name · отмена дивидендов замечена" else "$name · ${topic.label()}"
        is FundamentalChange -> {
            val listing = if (watched) "$name (наблюдение)" else name
            "$listing · изменения TTM у брокера · ${fact.metrics.joinToString { it.label() }} · проверка"
        }
        is RegistryChange -> buildString {
            append(name)
            if (watched) append(" (наблюдение)")
            append(" · ${topic.label()} · ${safeText(fact.agency)} · ${safeText(fact.previous)}")
            fact.current?.let { append(" → ${safeText(it)}") }
            append(" · реестр ЦБ, справочно")
        }
        is ScheduledReport, null -> "$name · ${topic.label()}"
    }
}

private fun Topic.label() = when (this) {
    Topic.POLICY_BREACH -> "нарушение политики"
    Topic.DRAWDOWN -> "просадка"
    Topic.DOWNGRADE -> "понижение рейтинга"
    Topic.UPGRADE -> "повышение рейтинга"
    Topic.WITHDRAWAL -> "отзыв рейтинга"
    Topic.USD -> "USD/RUB ЦБ"
    Topic.EUR -> "EUR/RUB ЦБ"
    Topic.CNY -> "CNY/RUB ЦБ"
    Topic.KEY_RATE -> "ключевая ставка ЦБ"
    Topic.IMOEX, Topic.RGBI -> name
    Topic.COMMODITY -> "сырьё"
    Topic.DIVIDEND -> "изменение дивидендов замечено"
    Topic.REPORT -> "отчёт по графику"
    Topic.FUNDAMENTALS -> "показатели TTM у брокера"
    Topic.OFFER -> "оферта"
    Topic.MATURITY -> "погашение"
    Topic.AMORTIZATION -> "амортизация"
    Topic.MOVE -> "движение цены"
    Topic.ROTATION -> "плановая проверка заголовков"
}

private fun MarketChange.compareWith(pages: ResearchPages, budget: ResearchBudget): String {
    val (publisher, unit) = when (window.series) {
        MarketSeries.KEY_RATE -> "ЦБ" to "%"
        MarketSeries.USD -> "ЦБ" to "₽"
        MarketSeries.EUR -> "ЦБ" to "₽"
        MarketSeries.CNY -> "ЦБ" to "₽"
        MarketSeries.IMOEX, MarketSeries.RGBI -> "Мосбиржа" to "п."
    }
    val link = "<a href=\"${escapeHtml(window.url)}\">$publisher</a>"
    val period = "${RuFormat.date(window.from)} → ${RuFormat.date(window.till)}"
    val query = budget.query() ?: return "Лимит сверок исчерпан."
    val actual = try { query.page { pages.observations(window) } } catch (_: Exception) { null }
        ?: return "Не удалось сверить · $link · $period"
    fun MarketValues.display() = "${previous.stripTrailingZeros().toPlainString()} → ${current.stripTrailingZeros().toPlainString()}"
        .replace('.', ',') + " $unit"
    return if (actual.previous.compareTo(saved.previous) == 0 && actual.current.compareTo(saved.current) == 0)
        "Значения совпали · $link · $period · ${actual.display()}"
    else "Значения расходятся · $period\nСохранено ${saved.display()} · $link ${actual.display()}"
}

/** One fixed page per issuer for the whole report, including empty and failed reads. */
private class DividendReview(private val pages: ResearchPages?, private val budget: ResearchBudget) {
    private val cache = mutableMapOf<DividendIssuer, Map<LocalDate, Money>>()

    fun compare(change: DividendChange, planned: Boolean): String {
        val date = "реестр ${RuFormat.date(change.record)}"
        val issuer = change.issuer ?: return date
        val saved = change.perShare ?: return date
        if (pages == null || !planned) return date
        val rows = cache.getOrPut(issuer) {
            try { budget.query()?.page { pages.issuerDividends(issuer) }.orEmpty() } catch (_: Exception) { emptyMap() }
        }
        val link = "<a href=\"${issuer.url}\">эмитент</a>"
        val official = rows[change.record]?.takeIf { it.currency == saved.currency && it.amount.signum() > 0 }
            ?: return "$date · Не удалось сверить · $link"
        fun amount(value: Money) = RuFormat.quantity(value.amount) + " ₽"
        return if (official == saved) "$date · Сумма на акцию совпала · ${amount(saved)} · $link"
        else "$date · Суммы на акцию расходятся\nСохранено ${amount(saved)} · $link ${amount(official)}"
    }
}

private class ReportReview(private val pages: ResearchPages?, private val budget: ResearchBudget) {
    private val cache = mutableMapOf<ReportIssuer, List<ListedStatement>>()

    fun describe(report: ScheduledReport, day: LocalDate, planned: Boolean, digest: Boolean): String {
        val month = report.endMonth ?: return "Период не указан"
        if (report.year !in 1900..2100) return "Год не указан"
        val period = when (report.period) {
            "PERIOD_TYPE_QUARTER" -> "${report.number} кв. ${report.year}"
            "PERIOD_TYPE_SEMIANNUAL" -> "${report.number}-е полугодие ${report.year}"
            else -> "${report.year} год"
        }
        val issuer = report.issuer ?: return period
        val link = "<a href=\"${issuer.url}\">Отчётность эмитента</a>"
        if (!planned) return "$period · $link · Публикация не подтверждена"
        val rows = cache.getOrPut(issuer) {
            try { pages?.let { budget.query()?.page { it.statements(issuer) } }.orEmpty() } catch (_: Exception) { emptyList() }
        }
        // A cumulative statement can end in the scheduled quarter without being a quarterly report.
        val matches = rows.filter { it.year == report.year && it.months == month && it.date == day }
        if (matches.isEmpty()) return "$period · $link · Публикация не подтверждена"
        val kinds = matches.map { it.kind }.distinct().joinToString(" и ") {
            when (it) {
                StatementKind.IFRS -> "МСФО"
                StatementKind.RAS -> "РСБУ"
                StatementKind.CONSOLIDATED -> "консолидированная отчётность"
            }
        }
        val hint = if (!digest && issuer == ReportIssuer.PHOR && report.period == "PERIOD_TYPE_ANNUAL")
            "\nПоследний годовой отчёт · /news financials PHOR" else ""
        return "$period · $link\nНа эту дату у эмитента $kinds за $month мес. ${report.year}$hint"
    }
}

private val publicationTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)

internal fun cbrLink(item: Headline, compact: Boolean = false) =
    "${publicationTime.format(item.publishedAt)} МСК · <a href=\"https://www.cbr.ru/press/event/?id=${item.id}\">${if (compact) safeText(item.title) else escapeHtml(item.title)}</a>"

internal class CbrReview(
    val matches: Map<ResearchEvent, Headline?>,
    val available: Boolean,
    val incomplete: Boolean,
) {
    fun linksFor(events: List<ResearchEvent>) =
        events.mapNotNull { matches[it] }.distinctBy { it.id }.take(LIMIT)

    companion object {
        const val LIMIT = 3
    }
}

/** Search the fetched page locally. A failed verification still consumes one article slot. */
internal fun eventNews(
    plan: EventScan,
    sharesEnabled: Boolean,
    feedIncomplete: Boolean,
    headlines: Map<Headline, Set<InstrumentUid>>,
    now: Instant,
    pages: ResearchPages? = null,
    cbr: CbrReview? = null,
    changes: String = "",
    articles: EventQueryPlan = EventQueryPlan(plan, matchTitles(plan, headlines, now), cbr, now.moscowDate(), pages != null),
    budget: ResearchBudget = ResearchBudget(),
    digest: Boolean = false,
    verify: (Headline) -> String,
): String {
    val triggers = plan.events
    val limitations = buildString {
        if (!sharesEnabled) append("\nКалендарь акций отключён.")
        if (plan.incomplete) append("\nПроверка неполная. Часть данных недоступна.")
        if (plan.missing.isNotEmpty()) append("\nНет сопоставимых данных · " + plan.missing.joinToString { it.label() })
    }
    // The digest reports per-feed coverage once for all sections, including headlines without events.
    val outages = if (digest) "" else buildString {
        if (feedIncomplete) append("\nЛента Мосбиржи недоступна или неполна.")
        if (cbr?.incomplete == true) append("\nЛента Банка России недоступна или неполна.")
    }
    if (triggers.isEmpty()) return changes.ifEmpty {
        if (digest) "В сохранённых данных новых событий нет." else "Нет событий для поиска по сохранённым данным."
    } + limitations + outages
    val shown = articles.shown
    val links = cbr?.linksFor(shown).orEmpty()
    val selected = articles.selected
    return buildString {
        append("<b>События портфеля и рынка</b>")
        append(limitations)
        if (changes.isNotEmpty()) append("\n\n$changes\n")
        val dividends = DividendReview(pages, budget)
        val reports = ReportReview(pages, budget)
        val verified = mutableMapOf<Int, String>()
        for (event in shown) {
            append("\n${event.description()} ${RuFormat.date(event.date)}")
            val match = articles.matches[event]
            val index = selected.indexOfFirst { it.id == match?.id }
            if (index >= 0) append(" · публикация ${index + 1}")
            else if (match != null) append(" · Текст публикации не запрашивался")
            val link = links.indexOf(cbr?.matches?.get(event))
            if (link >= 0) append(" · ЦБ ${link + 1}")
            val direct = event in articles.direct
            if (event.evidence is ScheduledReport) append("\n${reports.describe(event.evidence, event.date, direct, digest)}")
            if (event.evidence is DividendChange) append("\n${dividends.compare(event.evidence, direct)}")
            if (event.evidence is MarketChange && pages != null) {
                append("\n")
                if (direct) append(event.evidence.compareWith(pages, budget))
                else append("Лимит сверок исчерпан.")
            }
            // Execute in priority order, but keep long excerpts below the event list.
            if (index >= 0) verified.getOrPut(selected[index].id) { verify(selected[index]) }
        }
        if (shown.size < triggers.size) append("\nЕщё событий: ${triggers.size - shown.size}.")
        if (!digest && triggers.any { it.topic == Topic.FUNDAMENTALS }) append("\nВсе показатели · /news fundamentals")
        append(outages)
        if (shown.any { articles.matches[it] != null } || links.isNotEmpty()) append("\nСовпадение заголовка не подтверждает событие или причину движения цены.")
        else if (!digest && (!feedIncomplete || headlines.isNotEmpty() || cbr?.available == true)) append("\nВ доступных заголовках совпадений нет.")
        links.forEachIndexed { index, item ->
            append("\n<b>ЦБ ${index + 1}</b> · ${cbrLink(item, compact = digest)}")
        }
        selected.forEachIndexed { index, item ->
            append("\n\n<b>Публикация ${index + 1}</b>\n")
            append(verified.getValue(item.id))
        }
    }
}
