package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.domain.port.MarketSeries
import ru.enzolu.invest.domain.port.MarketWindow
import ru.enzolu.invest.domain.port.ResearchPages
import ru.enzolu.invest.domain.time.moscowDate

private val weekdays = listOf("понедельник", "вторник", "среду", "четверг", "пятницу", "субботу", "воскресенье")
private val mainSession = Regex(
    """^По итогам основной сессии в ([а-я]+) индекс МосБиржи составил """ +
        """([1-9][0-9]{0,5},[0-9]{2}) пункта \(([+-][0-9]{1,2}(?:,[0-9]{1,2})?)%\)(?=[,.]|$)"""
)

private fun BigDecimal.ru() = toPlainString().replace('.', ',')

/** Compare only an explicit final session summary, never a threshold in the headline or lead. */
internal fun indexCheck(
    text: String, published: Instant, pages: ResearchPages, query: ResearchBudget.Query, cachedOnly: Boolean,
): String? {
    val day = published.moscowDate()
    if (day.year !in 2025..2027 || MarketCalendar.expectedCloseDate(published) != day) return null
    val (weekday, points, change) = text.lineSequence().take(2).mapNotNull(mainSession::find)
        .singleOrNull()?.destructured ?: return null
    if (weekday != weekdays[day.dayOfWeek.value - 1]) return null

    val window = MarketWindow(MarketSeries.IMOEX, MarketCalendar.previousTradingDay(day), day)
    val cached = pages is DigestMarketChecks && pages.attempted(window)
    if (cachedOnly && !cached) return null
    val prices = runCatching {
        if (cached) pages.observations(window) else query.page { pages.observations(window) }
    }.getOrNull()?.takeIf { it.previous.signum() > 0 && it.current.signum() > 0 }
        ?: return "IMOEX сверить не удалось."

    val close = if (prices.current.compareTo(points.replace(',', '.').toBigDecimal()) == 0)
        "Закрытие IMOEX совпадает" else "<b>Расхождение по IMOEX</b> · Интерфакс $points"
    val reported = change.replace(',', '.').toBigDecimal()
    val difference = (prices.current - prices.previous).movePointRight(2)
    fun percent(scale: Int) = difference.divide(prices.previous, scale, RoundingMode.HALF_UP)
    val sameChange = percent(reported.scale()).compareTo(reported) == 0
    val status = if (sameChange) "Изменение совпадает с округлением" else "<b>Расхождение по изменению</b>"
    val source = """<a href="${escapeHtml(window.url)}">Мосбиржа от ${RuFormat.date(day)}</a>"""
    return "$close · $source · ${prices.current.ru()} пункта\n$status · Интерфакс $change% · биржа ${percent(2).ru()}%"
}
