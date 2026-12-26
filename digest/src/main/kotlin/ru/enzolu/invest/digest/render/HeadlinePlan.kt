package ru.enzolu.invest.digest.render

import java.time.Instant
import ru.enzolu.invest.digest.analysis.EventScan
import ru.enzolu.invest.digest.analysis.FundamentalChange
import ru.enzolu.invest.digest.analysis.RegistryChange
import ru.enzolu.invest.digest.analysis.ResearchEvent
import ru.enzolu.invest.digest.analysis.Topic
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.time.moscowDate

private val rating = Regex("""(?iuU)\bрейтинг\p{L}*""")
private val metricTerms = mapOf(
    Ttm.REVENUE to Regex("""(?iuU)\bвыручк\p{L}*\b"""),
    Ttm.PROFIT to Regex("""(?iuU)\b(?:прибыл(?:ь|и|ью|ей|ям|ями|ях)|убыт(?:ок|к(?:а|и|у|ом|е|ов|ам|ами|ах)))\b"""),
    Ttm.EBITDA to Regex("""(?iuU)\bEBITDA\b"""),
    Ttm.FCF to Regex("""(?iuU)\b(?:FCF|свободн\p{L}* денежн\p{L}* поток\p{L}*)\b"""),
)
private val terms = mapOf(
    Topic.DOWNGRADE to rating, Topic.UPGRADE to rating, Topic.WITHDRAWAL to rating,
    Topic.KEY_RATE to Regex("""(?iuU)\bключев\p{L}* ставк\p{L}*\b"""),
    Topic.USD to Regex("""(?iuU)\b(?:USD[/ ]?RUB|доллар\p{L}* США)\b"""),
    Topic.EUR to Regex("""(?iuU)\b(?:EUR[/ ]?RUB|евро\p{L}*)\b"""),
    Topic.CNY to Regex("""(?iuU)\b(?:CNY[/ ]?RUB|юан\p{L}*)\b"""),
    Topic.IMOEX to Regex("""(?iuU)\b(?:IMOEX|индекс\p{L}* (?:Мосбиржи|Московской биржи))\b"""),
    Topic.RGBI to Regex("""(?iuU)\bRGBI\b"""),
    Topic.COMMODITY to Regex("""(?iuU)\b(?:Brent|Gold|Natural Gas|нефт\p{L}*|золот\p{L}*|газ\p{L}*)\b"""),
    Topic.DIVIDEND to Regex("""(?iuU)\bдивиденд\p{L}*"""),
    Topic.REPORT to Regex("""(?iuU)\b(?:отч[её]т\p{L}*|МСФО|РСБУ|финансов\p{L}* результат\p{L}*)\b"""),
    Topic.OFFER to Regex("""(?iuU)\b(?:оферт\p{L}*|выкуп\p{L}*)"""),
    Topic.MATURITY to Regex("""(?iuU)\bпогашени\p{L}*"""),
    Topic.AMORTIZATION to Regex("""(?iuU)\bамортизаци\p{L}*"""),
)

internal fun matchTitles(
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
                event.topic == Topic.POLICY_BREACH || event.topic == Topic.DRAWDOWN -> false
                event.uid == null -> day == event.date && terms.getValue(event.topic).containsMatchIn(item.title)
                event.topic == Topic.MOVE -> exact && day == event.date
                event.topic == Topic.ROTATION -> exact && day in recent
                event.evidence is FundamentalChange -> exact && day in recent &&
                    event.evidence.metrics.any { metricTerms.getValue(it).containsMatchIn(item.title) }
                event.evidence is RegistryChange -> exact && day >= event.date && day in recent && rating.containsMatchIn(item.title)
                else -> exact && day in recent && terms.getValue(event.topic).containsMatchIn(item.title)
            }
        }
    }
}

internal fun EventScan.priorities(matched: (ResearchEvent) -> Boolean): List<ResearchEvent> {
    val (rotation, urgent) = events.partition { it.topic == Topic.ROTATION }
    val ranked = urgent.sortedWith(compareByDescending<ResearchEvent> { it.score }.thenByDescending(matched))
    return (ranked.distinctBy { it.uid ?: it.topic } + ranked).distinct() + rotation
}

private val marketTopics = mapOf(
    "Санкции" to Regex("""(?iuU)\bсанкци(?:я|и|й|ю|ей|ями|ям|ях|онн\p{L}*)\b"""),
    "Геополитика" to Regex("""(?iuU)\bгеополитик\p{L}*\b|\bгеополитическ\p{L}*\b"""),
    "Бюджет" to Regex("""(?iuU)\b(?:федеральн\p{L}* бюджет\p{L}*|бюджет\p{L}* (?:РФ|России)|бюджетн\p{L}* правил\p{L}*)\b"""),
    "Рынок" to Regex("""(?iuU)\b(?:фондов\p{L}* рын\p{L}*|рын(?:ок|к[аеу]|ком) (?:акций|облигаций|ценных бумаг)|финансов\p{L}* стабильност\p{L}*)\b"""),
)

internal fun Headline.marketTheme(now: Instant): String? {
    if (publishedAt > now || publishedAt.moscowDate() < now.moscowDate().minusDays(2)) return null
    return marketTopics.entries.firstOrNull { it.value.containsMatchIn(title) }?.key
}

private val inflationTitle = Regex("""(?iuU)\bинфляци\p{L}*\b""")

/** Additional subjects for the private digest only. Generic article selection keeps its own ranking. */
internal fun Headline.digestMarketTheme(now: Instant): String? {
    if (publishedAt > now || publishedAt.moscowDate() < now.moscowDate().minusDays(2)) return null
    fun mentions(topic: Topic) = terms.getValue(topic).containsMatchIn(title)
    return when {
        mentions(Topic.KEY_RATE) -> "Ключевая ставка"
        inflationTitle.containsMatchIn(title) -> "Инфляция"
        mentions(Topic.IMOEX) || mentions(Topic.RGBI) -> "Индексы"
        mentions(Topic.USD) || mentions(Topic.EUR) || mentions(Topic.CNY) -> "Валюта"
        else -> marketTheme(now)
    }
}

/** Rank the two feeds together, keeping article IDs and verification scoped to each publisher. */
internal class HeadlinePlan(
    scan: EventScan,
    moex: Map<Headline, Set<InstrumentUid>>,
    cbr: Map<Headline, Set<InstrumentUid>>,
    now: Instant,
) {
    private val moexMatches = matchTitles(scan, moex, now)
    val cbrMatches = matchTitles(scan, cbr, now)
    private val ranked = scan.priorities { moexMatches[it] != null || cbrMatches[it] != null }
    private val topics = (moex.keys + cbr.keys).mapNotNull { item ->
        item.marketTheme(now)?.let { item to it }
    }.toMap()

    fun label(item: Headline) = topics[item]?.let { " · $it" }.orEmpty()

    fun summary(items: List<Headline>): String {
        val count = items.count { it in topics }
        return if (count == 0) "Обзор рынка · в подборке нет заголовков по макротемам за три дня."
        else "Обзор рынка · заголовков по макротемам за три дня в подборке: $count."
    }

    fun exchange(items: List<Headline>, limit: Int) = select(items, moexMatches, limit)

    fun central(items: List<Headline>) = select(items, cbrMatches, CbrReview.LIMIT)

    private fun select(items: List<Headline>, matches: Map<ResearchEvent, Headline?>, limit: Int): List<Headline> {
        val available = items.toSet()
        val preferred = ranked.mapNotNull { matches[it] }.filter { it in available }
        val market = items.filter { it in topics }.sortedByDescending { it.publishedAt }.distinctBy { topics[it] }
        return (preferred + market + items).distinctBy { it.id }.take(limit)
    }
}
