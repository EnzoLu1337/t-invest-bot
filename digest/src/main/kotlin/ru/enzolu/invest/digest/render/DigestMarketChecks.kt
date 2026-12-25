package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.facts.DigestResearch
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.port.FetchedPage
import ru.enzolu.invest.domain.port.KEY_DECISION
import ru.enzolu.invest.domain.port.KEY_TABLE
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.RateTable
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.price.PriceBasis

/** Per digest. Retain the current endpoint of event comparisons, including failed attempts. */
internal class DigestMarketChecks(
    private val pages: ResearchPages,
    private val clock: Clock,
) : ResearchPages by pages {
    private val pairs = mutableMapOf<MarketWindow, MarketValues?>()

    private val release = lazy { runCatching { pages.keyDecision() }.getOrNull() }
    override fun keyDecision(): FetchedPage? = release.value

    fun meeting(budget: ResearchBudget, capturedAt: Instant): String? {
        val report = KeyRateReport(this, clock)
        val official = if (release.isInitialized()) report.parseDecision(release.value)
            else budget.query()?.let(report::readDecision)
        return official?.calendar(capturedAt)?.let { """<a href="$KEY_DECISION">Банк России</a> · $it""" }
    }

    private val tables = mutableMapOf<RateSource, RateTable?>()
    private val failures = mutableSetOf<RateSource>()
    private val keyPage = lazy { runCatching { pages.keyTable() }.getOrNull() }
    override fun keyTable(): FetchedPage? = keyPage.value

    fun failed(source: RateSource) = source in failures

    fun attempted(source: RateSource) = source in tables

    override fun rates(source: RateSource): RateTable? {
        if (source in tables) return tables[source]
        tables[source] = null
        return try {
            pages.rates(source).also { tables[source] = it }
        } catch (error: Exception) {
            failures += source
            throw error
        }
    }

    fun attempted(window: MarketWindow) = window in pairs

    override fun observations(window: MarketWindow): MarketValues? {
        if (window in pairs) return pairs[window]
        pairs[window] = null
        return pages.observations(window).also { pairs[window] = it }
    }

    fun finish(sheet: FactSheet, lines: List<String>, budget: ResearchBudget): DigestResearch {
        val checked = mutableSetOf<Fact>()
        val withheld = mutableSetOf<Fact>()
        val summary = mutableListOf<String>()
        val recent = sheet.date.minusDays(2)..sheet.date
        val fxGaps = mutableListOf<String>()
        val rates by lazy { readRates(this, clock, if (tables.size == RateSource.entries.size) null else budget.query()) }
        val table by lazy { budget.query()?.let { KeyRateReport(this, clock).readTable(it) } }
        for (fact in sheet.facts) {
            if (fact.accountRef != null || fact.instrumentRef != null) continue
            val value = fact.value as? FactValue.Decimal ?: continue
            val observations = mutableListOf<BigDecimal>()
            var primary = false
            val label: String
            when {
                fact.source == FactSource.CBR && fact.metric == FactMetric.KEY_RATE -> {
                    label = "Ключевая ставка"
                    if (fact.date in recent && value.unit == FactUnit.PERCENT && fact.dimension == null) {
                        val pair = pairs.entries.singleOrNull { it.key.series == MarketSeries.KEY_RATE }
                        val rate = when {
                            pair == null -> table?.takeIf { it.day == fact.date }?.raw?.replace(',', '.')?.toBigDecimalOrNull()
                            pair.key.till == fact.date -> pair.value?.current
                            else -> null
                        }
                        if (rate != null && rate.signum() > 0 && rate <= BigDecimal("30")) {
                            primary = true
                            observations += rate
                        }
                    }
                }
                fact.source == FactSource.CBR && fact.metric == FactMetric.FX -> {
                    val code = fact.dimension
                    if (code !in listOf("USD", "EUR", "CNY")) {
                        withheld += fact
                        continue
                    }
                    val status = when {
                        fact.date !in recent -> "STALE"
                        value.unit != FactUnit.RUB_PER_UNIT || value.currency?.code != code || value.amount.signum() <= 0 -> "INVALID"
                        else -> {
                            val windows = pairs.filterKeys { it.series.name == code && it.till == fact.date }
                                .values.mapNotNull { it?.current }
                            rates.check(requireNotNull(code), fact.date, value.amount, windows)
                        }
                    }
                    val detail = "$code · ${fxExplanation(status)} · ${RuFormat.date(fact.date)}"
                    summary += detail
                    if (status == "MATCH") checked += fact else {
                        withheld += fact
                        fxGaps += detail
                    }
                    continue
                }
                fact.source == FactSource.MOEX_ISS && fact.metric == FactMetric.INDEX_CLOSE -> {
                    val pair = pairs.entries.singleOrNull { it.key.series.name == fact.dimension &&
                        it.key.series in setOf(MarketSeries.IMOEX, MarketSeries.RGBI) && it.key.till == fact.date } ?: continue
                    label = pair.key.series.name
                    if (value.unit == FactUnit.POINTS && fact.priceBasis == PriceBasis.MAIN_SESSION_CLOSE) {
                        pair.value?.current?.let { primary = true; observations += it }
                    }
                }
                else -> continue
            }
            val status = when {
                observations.any { it.compareTo(value.amount) != 0 } -> "расхождение"
                !primary || value.amount.signum() <= 0 -> "нет подтверждения"
                else -> {
                    checked += fact
                    "совпадает"
                }
            }
            if (fact !in checked) withheld += fact
            summary += "$label · $status · ${RuFormat.date(fact.date)}"
        }
        val reviewed = checked + withheld
        val sources = buildList {
            if (reviewed.any { it.metric == FactMetric.KEY_RATE }) add("<a href=\"$KEY_TABLE\">Ставка ЦБ</a>")
            if (reviewed.any { it.metric == FactMetric.FX }) {
                add("<a href=\"${RateSource.CBR.url}\">Курсы ЦБ</a>")
                add("<a href=\"${RateSource.FINMARKET.url}\">Финмаркет</a>")
            }
        }
        val extra = if (summary.isEmpty()) emptyList() else listOf("<b>Сверка рыночных данных</b>") +
            summary + listOfNotNull(sources.joinToString(" · ").takeIf { it.isNotEmpty() })
        return DigestResearch(lines + extra, checked.toSet(), withheld.toSet(), fxGaps.distinct().take(3))
    }
}
