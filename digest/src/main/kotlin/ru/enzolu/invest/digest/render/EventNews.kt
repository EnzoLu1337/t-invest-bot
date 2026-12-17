package ru.enzolu.invest.digest.render

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.digest.analysis.DividendChange
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.MarketChange
import ru.enzolu.invest.digest.analysis.RegistryChange
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.ScheduledReport
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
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

private const val ARTICLE_LIMIT = 2
private const val PRIMARY_LIMIT = 2
private const val EVENT_LIMIT = 5

private val rating = Regex("""(?iuU)\bрейтинг\p{L}*""")
private val terms = mapOf(
    Topic.DOWNGRADE to rating, Topic.UPGRADE to rating, Topic.WITHDRAWAL to rating,
    Topic.KEY_RATE to Regex("""(?iuU)\bключев\p{L}* ставк\p{L}*\b"""),
    Topic.USD to Regex("""(?iuU)\b(?:USD[/ ]?RUB|доллар\p{L}* США)\b"""),
    Topic.IMOEX to Regex("""(?iuU)\b(?:IMOEX|индекс\p{L}* (?:Мосбиржи|Московской биржи))\b"""),
    Topic.RGBI to Regex("""(?iuU)\bRGBI\b"""),
    Topic.DIVIDEND to Regex("""(?iuU)\bдивиденд\p{L}*"""),
    Topic.REPORT to Regex("""(?iuU)\b(?:отч[её]т\p{L}*|МСФО|РСБУ|финансов\p{L}* результат\p{L}*)\b"""),
    Topic.OFFER to Regex("""(?iuU)\b(?:оферт\p{L}*|выкуп\p{L}*)"""),
    Topic.MATURITY to Regex("""(?iuU)\bпогашени\p{L}*"""),
    Topic.AMORTIZATION to Regex("""(?iuU)\bамортизаци\p{L}*"""),
)

private fun ResearchEvent.description(): String {
    val name = safeText(ticker)
    return when (val fact = evidence) {
        is MarketChange -> if (topic == Topic.KEY_RATE) {
            "Ключевая ставка ЦБ · ${RuFormat.rate(fact.saved.previous)} → ${RuFormat.rate(fact.saved.current)}"
        } else (if (topic == Topic.USD) "USD/RUB ЦБ" else name) + " · " + RuFormat.performance(fact.change)
        is DividendChange -> if (fact.cancelled) "$name · отмена дивидендов замечена" else "$name · ${topic.label()}"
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
    Topic.DOWNGRADE -> "понижение рейтинга"
    Topic.UPGRADE -> "повышение рейтинга"
    Topic.WITHDRAWAL -> "отзыв рейтинга"
    Topic.USD -> "USD/RUB ЦБ"
    Topic.KEY_RATE -> "ключевая ставка ЦБ"
    Topic.IMOEX, Topic.RGBI -> name
    Topic.DIVIDEND -> "изменение дивидендов замечено"
    Topic.REPORT -> "отчёт по графику"
    Topic.OFFER -> "оферта"
    Topic.MATURITY -> "погашение"
    Topic.AMORTIZATION -> "амортизация"
    Topic.MOVE -> "движение цены"
}

private fun MarketChange.compareWith(pages: ResearchPages): String {
    val (publisher, unit) = when (window.series) {
        MarketSeries.KEY_RATE -> "ЦБ" to "%"
        MarketSeries.USD -> "ЦБ" to "₽"
        MarketSeries.IMOEX, MarketSeries.RGBI -> "Мосбиржа" to "п."
    }
    val link = "<a href=\"${escapeHtml(window.url)}\">$publisher</a>"
    val period = "${RuFormat.date(window.from)} → ${RuFormat.date(window.till)}"
    val actual = try { pages.observations(window) } catch (_: Exception) { null }
        ?: return "Не удалось сверить · $link · $period"
    fun MarketValues.display() = "${previous.stripTrailingZeros().toPlainString()} → ${current.stripTrailingZeros().toPlainString()}"
        .replace('.', ',') + " $unit"
    return if (actual.previous.compareTo(saved.previous) == 0 && actual.current.compareTo(saved.current) == 0)
        "Значения совпали · $link · $period · ${actual.display()}"
    else "Значения расходятся · $period\nСохранено ${saved.display()} · $link ${actual.display()}"
}

/** One fixed page per issuer for the whole report, including empty and failed reads. */
private class DividendReview(private val pages: ResearchPages?) {
    private val cache = mutableMapOf<DividendIssuer, Map<LocalDate, Money>>()

    fun compare(change: DividendChange): String {
        val date = "реестр ${RuFormat.date(change.record)}"
        val issuer = change.issuer ?: return date
        val saved = change.perShare ?: return date
        if (pages == null || change.cancelled) return date
        val rows = cache.getOrPut(issuer) {
            try { pages.issuerDividends(issuer) } catch (_: Exception) { emptyMap() }
        }
        val link = "<a href=\"${issuer.url}\">эмитент</a>"
        val official = rows[change.record]?.takeIf { it.currency == saved.currency && it.amount.signum() > 0 }
            ?: return "$date · Не удалось сверить · $link"
        fun amount(value: Money) = RuFormat.quantity(value.amount) + " ₽"
        return if (official == saved) "$date · Сумма на акцию совпала · ${amount(saved)} · $link"
        else "$date · Суммы на акцию расходятся\nСохранено ${amount(saved)} · $link ${amount(official)}"
    }
}

private class ReportReview(private val pages: ResearchPages?, private val today: LocalDate) {
    private val cache = mutableMapOf<ReportIssuer, List<ListedStatement>>()

    fun describe(report: ScheduledReport, day: LocalDate): String {
        val month = report.endMonth ?: return "Период не указан"
        if (report.year !in 1900..2100) return "Год не указан"
        val period = when (report.period) {
            "PERIOD_TYPE_QUARTER" -> "${report.number} кв. ${report.year}"
            "PERIOD_TYPE_SEMIANNUAL" -> "${report.number}-е полугодие ${report.year}"
            else -> "${report.year} год"
        }
        val issuer = report.issuer ?: return period
        val link = "<a href=\"${issuer.url}\">Отчётность эмитента</a>"
        if (day > today) return "$period · $link · Публикация не подтверждена"
        val rows = cache.getOrPut(issuer) {
            try { pages?.statements(issuer).orEmpty() } catch (_: Exception) { emptyList() }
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
        val hint = if (issuer == ReportIssuer.PHOR && report.period == "PERIOD_TYPE_ANNUAL")
            "\nПоследний годовой отчёт · /news financials PHOR" else ""
        return "$period · $link\nНа эту дату у эмитента $kinds за $month мес. ${report.year}$hint"
    }
}

private val publicationTime = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)

internal fun cbrLink(item: Headline) =
    "${publicationTime.format(item.publishedAt)} МСК · <a href=\"https://www.cbr.ru/press/event/?id=${item.id}\">${escapeHtml(item.title)}</a>"

private fun matchTitles(
    plan: EventScan,
    headlines: Map<Headline, Set<InstrumentUid>>,
    now: Instant,
): Map<ResearchEvent, Headline?> {
    val recent = now.moscowDate().minusDays(2)..now.moscowDate()
    val ordered = headlines.keys.filter { it.publishedAt <= now }.sortedByDescending { it.publishedAt }
    return plan.events.associateWith { event ->
        ordered.firstOrNull { item ->
            val day = item.publishedAt.moscowDate()
            val exact = event.uid != null && event.uid in headlines.getValue(item)
            when {
                event.uid == null -> day == event.date && terms.getValue(event.topic).containsMatchIn(item.title)
                event.topic == Topic.MOVE -> exact && day == event.date
                event.evidence is RegistryChange -> exact && day >= event.date && day in recent && rating.containsMatchIn(item.title)
                else -> exact && day in recent && terms.getValue(event.topic).containsMatchIn(item.title)
            }
        }
    }
}

internal class CbrReview(
    plan: EventScan,
    headlines: Map<Headline, Set<InstrumentUid>>,
    now: Instant,
    val incomplete: Boolean,
    limitToOffered: Boolean = false,
) {
    val matches: Map<ResearchEvent, Headline?>
    val available = headlines.isNotEmpty()
    val offered: List<Headline>

    init {
        val all = matchTitles(plan, headlines, now)
        if (limitToOffered) {
            val ranked = plan.events.sortedByDescending { it.score }
            val first = ranked.distinctBy { it.uid ?: it.topic }
            val preferred = (first + ranked).mapNotNull { all[it] }
            offered = (preferred + headlines.keys).distinctBy { it.id }.take(LIMIT)
            matches = all.filterValues { it in offered }
        } else {
            offered = emptyList()
            matches = all
        }
    }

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
    verify: (Headline) -> String,
): String {
    val triggers = plan.events
    val limitations = buildString {
        if (!sharesEnabled) append("\nКалендарь акций отключён.")
        if (plan.incomplete) append("\nПроверка неполная. Часть данных недоступна.")
        if (plan.missing.isNotEmpty()) append("\nНет сопоставимых данных · " + plan.missing.joinToString { it.label() })
    }
    if (triggers.isEmpty()) return changes.ifEmpty { "Нет событий для поиска по сохранённым данным." } + limitations
    val candidates = matchTitles(plan, headlines, now)
    val ranked = triggers.sortedWith(compareByDescending<ResearchEvent> { it.score }.thenBy {
        candidates[it] == null && cbr?.matches?.get(it) == null
    })
    val first = ranked.distinctBy { it.uid ?: it.topic }
    val shown = (first + ranked).distinct().take(EVENT_LIMIT)
    val links = cbr?.linksFor(shown).orEmpty()
    val selected = shown.mapNotNull { candidates[it] }.distinctBy { it.id }.take(ARTICLE_LIMIT)
    return buildString {
        append("<b>События портфеля и рынка</b>")
        append(limitations)
        if (changes.isNotEmpty()) append("\n\n$changes\n")
        val dividends = DividendReview(pages)
        val reports = ReportReview(pages, now.moscowDate())
        var checks = 0
        for (event in shown) {
            append("\n${event.description()} ${RuFormat.date(event.date)}")
            val index = selected.indexOf(candidates[event])
            if (index >= 0) append(" · публикация ${index + 1}")
            val link = links.indexOf(cbr?.matches?.get(event))
            if (link >= 0) append(" · ЦБ ${link + 1}")
            if (event.evidence is ScheduledReport) append("\n${reports.describe(event.evidence, event.date)}")
            if (event.evidence is DividendChange) append("\n${dividends.compare(event.evidence)}")
            if (event.evidence is MarketChange && pages != null) {
                append("\n")
                if (checks++ < PRIMARY_LIMIT) append(event.evidence.compareWith(pages))
                else append("Лимит сверок исчерпан.")
            }
        }
        if (shown.size < triggers.size) append("\nЕщё событий: ${triggers.size - shown.size}.")
        if (feedIncomplete) append("\nЛента Мосбиржи недоступна или неполна.")
        if (cbr?.incomplete == true) append("\nЛента Банка России недоступна или неполна.")
        if (selected.isNotEmpty() || links.isNotEmpty()) append("\nСовпадение заголовка не подтверждает событие или причину движения цены.")
        else if (!feedIncomplete || headlines.isNotEmpty() || cbr?.available == true) append("\nВ доступных заголовках совпадений нет.")
        links.forEachIndexed { index, item ->
            append("\n<b>ЦБ ${index + 1}</b> · ${cbrLink(item)}")
        }
        selected.forEachIndexed { index, item ->
            append("\n\n<b>Публикация ${index + 1}</b>\n")
            append(verify(item))
        }
    }
}
