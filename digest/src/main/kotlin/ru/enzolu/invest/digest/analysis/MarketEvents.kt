package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketValues
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.time.moscowDate

private val MarketSeries.topic get() = when (this) {
    MarketSeries.IMOEX -> Topic.IMOEX
    MarketSeries.RGBI -> Topic.RGBI
    MarketSeries.KEY_RATE -> Topic.KEY_RATE
    MarketSeries.USD -> Topic.USD
    MarketSeries.EUR -> Topic.EUR
    MarketSeries.CNY -> Topic.CNY
}

internal sealed interface EventEvidence
internal data class MarketChange(
    val window: MarketWindow,
    val saved: MarketValues,
) : EventEvidence {
    val change get() = Ratio((saved.current - saved.previous).divide(saved.previous, BigMath.MC))
}

/** Local front-month observation pair. Contract identity must match across both dates. */
internal data class CommodityChange(
    val previous: CommodityFuture,
    val current: CommodityFuture,
) : EventEvidence {
    val change get() = (current.close - previous.close).divide(previous.close, BigMath.MC)
}

/** Strict pairs only. CBR effective dates do not use the MOEX trading calendar. */
internal fun marketEvents(store: MarketStore, now: Instant): EventScan {
    val today = now.moscowDate()
    val end = MarketCalendar.expectedCloseDate(now)
    val start = MarketCalendar.previousTradingDay(end)
    val events = mutableListOf<ResearchEvent>()
    val missing = mutableSetOf<Topic>()
    fun <T> read(block: () -> List<T>) = try { block() } catch (_: RuntimeException) { emptyList<T>() }
    fun record(series: MarketSeries, from: LocalDate, till: LocalDate, before: BigDecimal, after: BigDecimal, threshold: Int) {
        if ((after - before).abs().movePointRight(2) <= before * threshold.toBigDecimal()) return
        val topic = series.topic
        val window = MarketWindow(series, from, till)
        events += ResearchEvent(null, when (topic) {
            Topic.USD -> "USD/RUB"
            Topic.CNY -> "CNY/RUB"
            Topic.EUR -> "EUR/RUB"
            else -> topic.name
        }, till, topic,
            MarketChange(window, MarketValues(before, after)))
    }
    for (series in listOf(MarketSeries.IMOEX, MarketSeries.RGBI)) {
        val topic = series.topic
        val bars = read { store.bars.findRange(topic.name, "SNDX", start, end) }.sortedBy { it.date }
        if (bars.map { it.date } != listOf(start, end) || bars.any {
                it.secid != topic.name || it.board != "SNDX" || it.unit != QuoteUnit.POINTS || it.close.signum() <= 0
            }) {
            missing += topic
            continue
        }
        record(series, start, end, bars.first().close, bars.last().close, if (topic == Topic.IMOEX) 2 else 1)
    }

    val yesterday = today.minusDays(1)
    val previousFixing = if (today.dayOfWeek == DayOfWeek.TUESDAY) today.minusDays(3) else yesterday
    for ((currency, series, topic) in listOf(
        Triple(CurrencyCode.USD, MarketSeries.USD, Topic.USD),
        Triple(CurrencyCode("EUR"), MarketSeries.EUR, Topic.EUR),
        Triple(CurrencyCode.CNY, MarketSeries.CNY, Topic.CNY),
    )) {
        val fx = read { store.fxRates.findRange(previousFixing, today) }
            .filter { it.currency == currency }.sortedBy { it.date }
        if (fx.lastOrNull()?.date != today || fx.getOrNull(fx.lastIndex - 1)?.date !in setOf(previousFixing, yesterday))
            missing += topic
        else {
            val prior = fx[fx.lastIndex - 1]
            record(series, prior.date, today, prior.rubPerUnit, fx.last().rubPerUnit, 2)
        }
    }

    val rates = read { store.keyRates.findRange(today.minusDays(5), today) }.sortedBy { it.date }
    val pairs = rates.zipWithNext().filter { (a, b) ->
        b.date in today.minusDays(2)..today && (a.date.plusDays(1) == b.date ||
            (a.date.dayOfWeek == DayOfWeek.FRIDAY && a.date.plusDays(3) == b.date))
    }
    if (pairs.lastOrNull()?.second?.date != today) missing += Topic.KEY_RATE
    pairs.lastOrNull { (a, b) -> a.percent.compareTo(b.percent) != 0 }?.let { (a, b) ->
        record(MarketSeries.KEY_RATE, a.date, b.date, a.percent, b.percent, 0)
    }
    store.commodities?.let { repository ->
        for (kind in CommodityFutureKind.entries) {
            val previousDay = MarketCalendar.previousTradingDay(end)
            val rows = read { repository.findRange(kind, previousDay.minusDays(2), end) }
                .filter { it.date <= end }
                .sortedBy { it.date }
            val current = rows.lastOrNull()?.takeIf { it.date == end }
            val previous = rows.dropLast(1).lastOrNull()?.takeIf { it.date == previousDay }
            if (previous != null && current != null && previous.secid == current.secid &&
                previous.contractDate == current.contractDate &&
                (current.close - previous.close).abs().movePointRight(2) > previous.close *
                if (kind == CommodityFutureKind.BRENT) 4.toBigDecimal() else 2.toBigDecimal()) {
                events += ResearchEvent(null, kind.label, current.date, Topic.COMMODITY, CommodityChange(previous, current))
            }
        }
    }
    return EventScan(events, missing.isNotEmpty(), missing)
}

private val CommodityFutureKind.label: String
    get() = when (this) {
        CommodityFutureKind.BRENT -> "Brent"
        CommodityFutureKind.GOLD -> "Gold"
        CommodityFutureKind.NATURAL_GAS -> "Natural Gas"
    }
