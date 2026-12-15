package ru.enzolu.invest.telegram

import ru.enzolu.invest.telegram.api.BotCommand
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

internal enum class Action(val label: String, val description: String) {
    PORTFOLIO("💼 Портфель", "Обновить портфель и сохранить снимок дня"),
    MARKET("📊 Рынок", "Индексы, ставка и курсы по последнему сбору"),
    DIGEST("📰 Сводка", "Получить сводку по сохранённым данным"),
    CALENDAR("📅 Календарь", "События сегодня и на 30 дней по сохранённым данным"),
    INCOME("💰 Доходы", "Выплаты, расходы и результат по бумагам за период"),
    DIVIDENDS("💵 Дивиденды", "Зачисления и оценки выплат по месяцам"),
    DIVIDEND_DETAILS("📋 Подробности выплат", ""),
    DIVIDEND_HISTORY("📜 История", ""),
    CHECK("🧮 Проверка", "Проверить сделку без выставления заявки"),
    MENU("⚙️ Меню", "Показать клавиатуру"),
    HELP("Справка", "Показать список команд"),
    HIDE("Скрыть", "Убрать клавиатуру"),
    CANCEL("Отмена", "Отменить пошаговую проверку");

    val token = name.lowercase()
    val callback = "n1:$token"
}

class Navigation(digest: Boolean, corporate: Boolean) {
    private val destinations = mapOf(
        Action.PORTFOLIO to listOf(Action.INCOME, Action.DIVIDENDS, Action.CALENDAR, Action.DIGEST),
        Action.MARKET to listOf(Action.PORTFOLIO, Action.DIGEST),
        Action.DIGEST to listOf(Action.PORTFOLIO, Action.MARKET, Action.CALENDAR, Action.INCOME),
        Action.CALENDAR to listOf(Action.DIVIDENDS, Action.INCOME, Action.PORTFOLIO),
        Action.DIVIDENDS to listOf(Action.DIVIDEND_DETAILS, Action.DIVIDEND_HISTORY, Action.CALENDAR, Action.INCOME),
        Action.DIVIDEND_DETAILS to listOf(Action.DIVIDENDS, Action.DIVIDEND_HISTORY),
        Action.DIVIDEND_HISTORY to listOf(Action.DIVIDENDS, Action.DIVIDEND_DETAILS),
        Action.INCOME to listOf(Action.DIVIDENDS, Action.CALENDAR, Action.PORTFOLIO),
        Action.CHECK to listOf(Action.CHECK, Action.PORTFOLIO),
    )
    private val enabled = Action.entries.filter {
        when (it) {
            Action.DIGEST -> digest
            Action.CALENDAR, Action.DIVIDENDS, Action.DIVIDEND_DETAILS, Action.DIVIDEND_HISTORY, Action.INCOME -> corporate
            else -> true
        }
    }
    private val listed = enabled.filterNot { it == Action.DIVIDEND_DETAILS || it == Action.DIVIDEND_HISTORY }
    internal val commands = listed.map { BotCommand(it.token, it.description) }
    private val shortcuts = listed.filter { it in destinations || it == Action.MENU }
    internal val keyboard = Markup.Keyboard(shortcuts.map { it.label }.chunked(2))
    internal fun shortcut(text: String) = shortcuts.find { it.label == text }
    internal fun target(data: String) = enabled.find { (it in destinations || it == Action.MENU) && it.callback == data }
    internal fun command(token: String) = listed.find { it.token == token }

    internal fun related(source: Action): Markup.Inline {
        val actions = destinations.getValue(source).filter { it in enabled }.ifEmpty { listOf(Action.MENU) }
        return Markup.Inline(actions.map { Button(it.label, it.callback) }.chunked(2))
    }

    fun digestButtons() = related(Action.DIGEST)

    internal fun help(interactive: Boolean) = buildString {
        append("<b>Команды</b>")
        for (action in listed) {
            if (!interactive && action in listOf(Action.MENU, Action.HIDE, Action.CANCEL)) continue
            if (action == Action.CHECK) {
                if (interactive) append("\n/check: пошаговая проверка без заявки")
                append("\n/check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]: проверка без заявки")
            } else append("\n/${action.token}: ${action.description}")
        }
        if (Action.INCOME in enabled) append("\nКалендарь и доходы используют сохранённые данные. /dividends при необходимости обновляет портфель.")
    }
}
