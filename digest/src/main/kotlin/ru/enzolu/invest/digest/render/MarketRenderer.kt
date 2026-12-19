package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.digest.analysis.CurveTenor
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.FxQuote
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.KeyRateView
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.money.Ratio

/** `/market` text in Telegram HTML; every tag stays within one line. */
class MarketRenderer {

    fun render(snapshot: MarketSnapshot): String {
        val (main, sector) = snapshot.indices.partition { it.series.secid in MAIN_ORDER }
        val lines = mutableListOf(
            "<b>Рынок</b> · ${TIME.format(snapshot.takenAt)} МСК",
            "<b>Индексы</b> · закрытие основной сессии" + (sessionDate(main)?.let { " ${RuFormat.date(it)}" } ?: ""),
        )
        main.sortedBy { MAIN_ORDER.indexOf(it.series.secid) }.forEach { lines += "• " + mainIndex(it) }
        lines += "Отраслевые: " + sector.joinToString(" · ") { sectorIndex(it) }
        lines += "<b>ЦБ</b>"
        lines += "Ключевая ставка: " + (snapshot.keyRate?.let { keyRate(it) } ?: NO_DATA)
        lines += if (snapshot.fx.isEmpty()) "Курсы ЦБ: $NO_DATA" else fx(snapshot.fx)
        snapshot.exchangeCny?.let { lines += exchangeCny(it) }
        snapshot.breadth?.let { lines += breadth(it) }
        if (snapshot.commodities.isNotEmpty()) {
            lines += "<b>Сырьё FORTS</b>"
            lines += snapshot.commodities.joinToString(" · ", transform = ::commodity)
        }
        val curveDate = snapshot.curveDate
        if (curveDate == null || snapshot.curve.isEmpty()) {
            lines += "Кривая ОФЗ: $NO_DATA"
        } else {
            lines += "<b>Кривая ОФЗ</b> · ${RuFormat.date(curveDate)}"
            lines += snapshot.curve.joinToString(" · ") { tenor(it) }
        }
        return lines.joinToString("\n")
    }

    /** The fresh close date of the main indices: the header time is the request time, not the session date. */
    private fun sessionDate(main: List<IndexQuote>): LocalDate? =
        main.filter { it.freshness == Freshness.FRESH }.mapNotNull { it.stats?.lastDate }.maxOrNull()

    private fun mainIndex(quote: IndexQuote): String {
        val name = escapeHtml(quote.series.secid)
        val stats = quote.stats ?: return "$name $NO_DATA"
        val change = stats.dayChange?.let { " (${RuFormat.change(it)})" } ?: ""
        val stale = if (quote.freshness == Freshness.FRESH) "" else " · закрытие ${RuFormat.date(stats.lastDate)}"
        return "$name ${RuFormat.number(stats.lastClose, 2)}$change$stale"
    }

    private fun sectorIndex(quote: IndexQuote): String {
        val name = escapeHtml(quote.series.secid)
        val stats = quote.stats ?: return "$name $NO_DATA"
        val change = stats.dayChange?.let { RuFormat.change(it) } ?: NO_DATA
        val stale = if (quote.freshness == Freshness.FRESH) "" else " (${RuFormat.date(stats.lastDate)})"
        return "$name $change$stale"
    }

    private fun keyRate(rate: KeyRateView): String {
        val since = rate.since?.let { " с ${RuFormat.date(it)}" } ?: ""
        val previous = rate.previousPercent?.let { " (было ${RuFormat.rate(it)})" } ?: ""
        return RuFormat.rate(rate.percent) + since + previous
    }

    private fun fx(quotes: List<FxQuote>): String =
        quotes.joinToString(" · ") { quote ->
            "${escapeHtml(quote.rate.currency.code)} ${RuFormat.number(quote.rate.rubPerUnit, 4)} ₽" +
                (quote.change?.let { " (${RuFormat.change(it)})" } ?: "")
        } + " — курсы на ${RuFormat.date(quotes.maxOf { it.rate.date })}"

    private fun exchangeCny(quote: IndexQuote): String {
        val stats = quote.stats ?: return "CNY/RUB TOM: $NO_DATA"
        val change = stats.dayChange?.let { " (${RuFormat.change(it)})" } ?: ""
        val stale = if (quote.freshness == Freshness.FRESH) "" else " · закрытие ${RuFormat.date(stats.lastDate)}"
        return "CNY/RUB TOM ${RuFormat.number(stats.lastClose, 4)} ₽$change$stale"
    }

    private fun breadth(value: ru.enzolu.invest.domain.market.MarketBreadth): String {
        val turnover = value.tradedValue?.let { " · оборот ${RuFormat.number(it, 0)} ₽" }.orEmpty()
        return "Ширина TQBR · рост ${value.advancers} · падение ${value.decliners} · без изменения ${value.unchanged}$turnover"
    }

    private fun commodity(value: CommodityFuture): String {
        val name = when (value.kind) {
            CommodityFutureKind.BRENT -> "Brent"
            CommodityFutureKind.GOLD -> "Gold"
            CommodityFutureKind.NATURAL_GAS -> "Natural gas"
        }
        val change = value.previousClose?.let {
            Ratio(value.close.divide(it, BigMath.MC) - BigDecimal.ONE)
        }?.let { " (${RuFormat.change(it)})" }.orEmpty()
        return "$name ${RuFormat.number(value.close, 2)}$change · контракт до ${RuFormat.date(value.contractDate)}"
    }

    private fun tenor(tenor: CurveTenor): String {
        val change = tenor.change?.let { " (${RuFormat.pp(it)})" } ?: ""
        return "${tenorLabel(tenor.tenorYears)} ${RuFormat.percentValue(tenor.yieldPercent)}$change"
    }

    /** Matched by value: a 1.5-year tenor is not "1 год". */
    private fun tenorLabel(years: BigDecimal): String =
        TENOR_LABELS.entries.firstOrNull { it.key.compareTo(years) == 0 }?.value ?: "${RuFormat.quantity(years)} г."

    private companion object {
        const val NO_DATA = "нет данных"
        /** Spec §7.1 mandatory indices, in display order; the other catalogue indices are sector indices. */
        val MAIN_ORDER = listOf("IMOEX", "MCFTR", "RGBI", "RGBITR")
        val TENOR_LABELS: Map<BigDecimal, String> =
            mapOf(BigDecimal(1) to "1 год", BigDecimal(3) to "3 года", BigDecimal(5) to "5 лет", BigDecimal(10) to "10 лет")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
    }
}
