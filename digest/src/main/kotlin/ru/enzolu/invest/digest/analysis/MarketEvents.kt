package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.time.moscowDate

internal sealed interface EventEvidence
internal data class IndexOrFxChange(val change: Ratio) : EventEvidence
internal data class KeyRateChange(val previous: BigDecimal, val current: BigDecimal) : EventEvidence

/** Strict pairs only. CBR effective dates do not use the MOEX trading calendar. */
internal fun marketEvents(store: MarketStore, now: Instant): EventScan {
    val today = now.moscowDate()
    val end = MarketCalendar.expectedCloseDate(now)
    val start = MarketCalendar.previousTradingDay(end)
    val events = mutableListOf<ResearchEvent>()
    val missing = mutableSetOf<Topic>()
    fun <T> read(block: () -> List<T>) = try { block() } catch (_: RuntimeException) { emptyList<T>() }
    fun change(before: BigDecimal, after: BigDecimal, threshold: Int): IndexOrFxChange? {
        if ((after - before).abs().movePointRight(2) <= before * threshold.toBigDecimal()) return null
        return IndexOrFxChange(Ratio((after - before).divide(before, BigMath.MC)))
    }
    for (topic in listOf(Topic.IMOEX, Topic.RGBI)) {
        val bars = read { store.bars.findRange(topic.name, "SNDX", start, end) }.sortedBy { it.date }
        if (bars.map { it.date } != listOf(start, end) || bars.any {
                it.secid != topic.name || it.board != "SNDX" || it.unit != QuoteUnit.POINTS || it.close.signum() <= 0
            }) {
            missing += topic
            continue
        }
        change(bars.first().close, bars.last().close, if (topic == Topic.IMOEX) 2 else 1)?.let {
            events += ResearchEvent(null, topic.name, end, topic, it)
        }
    }

    val yesterday = today.minusDays(1)
    val previousFixing = if (today.dayOfWeek == DayOfWeek.TUESDAY) today.minusDays(3) else yesterday
    val fx = read { store.fxRates.findRange(previousFixing, today) }
        .filter { it.currency == CurrencyCode.USD }.sortedBy { it.date }
    if (fx.lastOrNull()?.date != today || fx.getOrNull(fx.lastIndex - 1)?.date !in setOf(previousFixing, yesterday))
        missing += Topic.USD
    else change(fx[fx.lastIndex - 1].rubPerUnit, fx.last().rubPerUnit, 2)?.let {
        events += ResearchEvent(null, "USD/RUB", today, Topic.USD, it)
    }

    val rates = read { store.keyRates.findRange(today.minusDays(5), today) }.sortedBy { it.date }
    val pairs = rates.zipWithNext().filter { (a, b) ->
        b.date in today.minusDays(2)..today && (a.date.plusDays(1) == b.date ||
            (a.date.dayOfWeek == DayOfWeek.FRIDAY && a.date.plusDays(3) == b.date))
    }
    if (pairs.lastOrNull()?.second?.date != today) missing += Topic.KEY_RATE
    pairs.lastOrNull { (a, b) -> a.percent.compareTo(b.percent) != 0 }?.let { (a, b) ->
        events += ResearchEvent(null, "KEY_RATE", b.date, Topic.KEY_RATE, KeyRateChange(a.percent, b.percent))
    }
    return EventScan(events, missing.isNotEmpty(), missing)
}
