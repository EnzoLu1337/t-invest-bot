package ru.enzolu.invest.digest.render

import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.port.Watchlist

class WatchCommand(
    private val store: Watchlist,
    private val lookup: (String, String?) -> Instrument?,
) {
    internal fun entries() = store.entries()

    fun ideas(): String = buildString {
        append("<b>Список наблюдения</b>")
        val items = entries()
        if (items.isEmpty()) append(" пока пуст.")
        for (item in items) append("\n• ${safeText(item.ticker)} · ${safeText(item.board)}")
        append("\n\nРучной список без оценки и рекомендаций.\n/watch ТИКЕР [КЛАСС] · добавить\n/unwatch ТИКЕР [КЛАСС] · убрать")
    }

    fun watch(args: String): String {
        val (ticker, board) = parse(args) ?: return "/watch ТИКЕР [КЛАСС] · например /watch SBER TQBR"
        val instrument = try {
            lookup(ticker, board)
        } catch (_: BrokerException) {
            return "Справочник брокера недоступен. Список не изменён."
        } ?: return "Нет однозначного совпадения. Уточните тикер и класс, например /watch SBER TQBR"
        if (instrument.qualifiedOnly || instrument.currency != CurrencyCode.RUB || instrument.type == InstrumentType.CURRENCY)
            return "Доступно наблюдение за рублёвыми акциями, фондами и облигациями без ограничения для квалифицированных инвесторов."
        val item = Watched(instrument.uid, ticker, instrument.classCode, instrument.isin)
        return if (store.add(item)) "Добавлено в /ideas · $ticker ${safeText(item.board)}"
        else "Запись уже есть в /ideas. Список не изменён."
    }

    fun unwatch(args: String): String {
        val (ticker, board) = parse(args) ?: return "/unwatch ТИКЕР [КЛАСС]"
        val matches = entries().filter { it.ticker == ticker && (board == null || it.board == board) }
        if (matches.size > 1) return "Уточните класс из /ideas · /unwatch ТИКЕР КЛАСС"
        val item = matches.singleOrNull()
        return if (item != null && store.remove(item.uid)) "Убрано из /ideas · $ticker ${safeText(item.board)}"
        else "Бумаги нет в /ideas."
    }

    private fun parse(args: String): Pair<String, String?>? {
        val parts = args.trim().uppercase().split(Regex("""\s+"""))
        if (parts.size !in 1..2 || parts.any { it.length > 64 || CheckParser.ticker(it) == null }) return null
        return parts.first() to parts.getOrNull(1)
    }
}
