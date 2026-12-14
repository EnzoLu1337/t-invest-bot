package ru.enzolu.invest.telegram

import ru.enzolu.invest.telegram.api.BotCommand
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

internal enum class Action(val label: String, val description: String) {
    PORTFOLIO("💼 Портфель", "Обновить портфель и сохранить снимок дня"),
    MARKET("📊 Рынок", "Индексы, ставка и курсы по последнему сбору"),
    DIGEST("📰 Сводка", "Получить сводку по сохранённым данным"),
    CALENDAR("📅 Календарь", "События сегодня и на 30 дней по сохранённым данным"),
    INCOME("💰 Доходы", "Зачисленные дивиденды и купоны с начала года"),
    DIVIDENDS("💵 Дивиденды", "Дивиденды по сохранённому графику"),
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
        Action.DIVIDENDS to listOf(Action.CALENDAR, Action.INCOME, Action.PORTFOLIO),
        Action.INCOME to listOf(Action.DIVIDENDS, Action.CALENDAR, Action.PORTFOLIO),
        Action.CHECK to listOf(Action.CHECK, Action.PORTFOLIO),
    )
    private val enabled = Action.entries.filter {
        when (it) {
            Action.DIGEST -> digest
            Action.CALENDAR, Action.DIVIDENDS, Action.INCOME -> corporate
            else -> true
        }
    }
    internal val commands = enabled.map { BotCommand(it.token, it.description) }
    private val shortcuts = enabled.filter { it in destinations || it == Action.MENU }
    internal val keyboard = Markup.Keyboard(shortcuts.map { it.label }.chunked(2))
    internal fun shortcut(text: String) = shortcuts.find { it.label == text }
    internal fun target(data: String) = shortcuts.find { it.callback == data }
    internal fun command(token: String) = enabled.find { it.token == token }

    internal fun related(source: Action): Markup.Inline {
        val actions = destinations.getValue(source).filter { it in enabled }.ifEmpty { listOf(Action.MENU) }
        return Markup.Inline(actions.map { Button(it.label, it.callback) }.chunked(2))
    }

    fun digestButtons() = related(Action.DIGEST)

    internal fun help(interactive: Boolean) = buildString {
        append("<b>Команды</b>")
        for (action in enabled) {
            if (!interactive && action in listOf(Action.MENU, Action.HIDE, Action.CANCEL)) continue
            if (action == Action.CHECK) {
                if (interactive) append("\n/check: пошаговая проверка без заявки")
                append("\n/check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]: проверка без заявки")
            } else append("\n/${action.token}: ${action.description}")
        }
        if (Action.INCOME in enabled) append("\nКалендарь, дивиденды и доходы используют сохранённые данные.")
    }
}
