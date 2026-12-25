package ru.enzolu.invest.telegram

import ru.enzolu.invest.telegram.api.BotCommand
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

internal enum class Action(val label: String, val description: String) {
    PORTFOLIO("💼 Портфель", "Обновить портфель и сохранить снимок дня"),
    PORTFOLIO_DETAILS("📋 Подробно", ""),
    MARKET("📊 Рынок", "Индексы, ставка и курсы по последнему сбору"),
    NEWS("🗞 Новости", "Публикации Мосбиржи и Банка России"),
    IDEAS("🔎 Идеи", "Акции, облигации, фонды и список наблюдения"),
    REVIEW("🧭 Ревью", "Проверки портфеля, рынок и новые кандидаты"),
    WATCH("Добавить", "Добавить в наблюдение · /watch SBER TQBR"),
    UNWATCH("Убрать", "Убрать из наблюдения · /unwatch SBER TQBR"),
    POSITION("Позиция", "Позиция по снимкам · /position SBER"),
    WHY("Разбор", "Основания решения из сводки · /why 1"),
    DEEP("Разбор вопроса", "Подробный разбор по сохранённым данным · /deep вопрос"),
    COST("Расходы ИИ", "Запросы, токены и стоимость за сегодня"),
    EVALUATION("📈 Оценка", "Качество официальных рекомендаций"),
    STATUS("🩺 Статус", "Свежесть данных, синхронизация и лимиты"),
    SHADOW("🧪 Shadow", "Песочная торговля и сверка заявок"),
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

    val privateOnly get() = this in setOf(DEEP, WHY, COST, EVALUATION, STATUS, SHADOW, NEWS, POSITION, IDEAS, REVIEW, WATCH, UNWATCH, MENU, HIDE, CANCEL)
    val token = name.lowercase()
    val callback = "n1:$token"
}

class Navigation(digest: Boolean, corporate: Boolean, research: Boolean = false, watch: Boolean = false,
                 private val eventResearch: Boolean = false, private val financialMonitor: Boolean = false,
                 private val fundamentals: Boolean = false, private val macro: Boolean = false,
                 cost: Boolean = false, private val webSearch: Boolean = false, why: Boolean = false, assistant: Boolean = false,
                 evaluation: Boolean = false, status: Boolean = false, shadow: Boolean = false, review: Boolean = false) {
    private val destinations = mapOf(
        Action.PORTFOLIO_DETAILS to listOf(Action.PORTFOLIO, Action.INCOME, Action.DIVIDENDS),
        Action.PORTFOLIO to listOf(Action.PORTFOLIO_DETAILS, Action.INCOME, Action.DIVIDENDS, Action.CALENDAR, Action.DIGEST),
        Action.MARKET to listOf(Action.PORTFOLIO, Action.DIGEST, Action.NEWS),
        Action.NEWS to listOf(Action.IDEAS, Action.MARKET, Action.PORTFOLIO_DETAILS),
        Action.IDEAS to listOf(Action.NEWS, Action.PORTFOLIO_DETAILS),
        Action.REVIEW to listOf(Action.CHECK, Action.PORTFOLIO, Action.NEWS),
        Action.STATUS to listOf(Action.PORTFOLIO, Action.MARKET, Action.DIGEST),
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
            Action.NEWS, Action.POSITION -> research
            Action.WATCH, Action.UNWATCH, Action.IDEAS -> watch
            Action.DEEP -> assistant
            Action.WHY -> why
            Action.COST -> cost
            Action.EVALUATION -> evaluation
            Action.STATUS -> status
            Action.SHADOW -> shadow
            Action.REVIEW -> review
            Action.DIGEST -> digest
            Action.CALENDAR, Action.DIVIDENDS, Action.DIVIDEND_DETAILS, Action.DIVIDEND_HISTORY, Action.INCOME -> corporate
            else -> true
        }
    }
    private val listed = enabled.filterNot { it == Action.PORTFOLIO_DETAILS || it == Action.DIVIDEND_DETAILS || it == Action.DIVIDEND_HISTORY }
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
            if (!interactive && action.privateOnly) continue
            if (action == Action.CHECK) {
                if (interactive) append("\n/check: пошаговая проверка без заявки")
                append("\n/check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]: проверка без заявки")
            } else append("\n/${action.token}: ${action.description}")
        }
        append("\n/portfolio full · подробный отчёт по сохранённым снимкам")
        if (interactive && fundamentals) append("\n/news fundamentals · показатели акций у брокера")
        if (interactive && financialMonitor) append("\n/news changes · существенные изменения в отчётах")
        if (interactive && macro) append("\n/news macro · ставка ЦБ и сверка курсов без ИИ\n/news macro history · история ИПЦ и аукционов ОФЗ\n/news web · Интерфакс без ИИ\n/news web index · сверка IMOEX с биржей\n/news web fx · сверка курсов с ЦБ")
        if (interactive && webSearch) append("\n/news web search · поиск через OmniRoute")
        if (interactive && eventResearch) append("\n/news events · новости по событиям в портфеле")
        if (interactive && Action.REVIEW in enabled) append("\n/review · проверка портфеля, рынка и новых кандидатов с ИИ" +
            "\n/review latest · последнее ревью без нового запроса к ИИ")
        if (interactive && Action.POSITION in enabled) append("\nМожно спросить «Сколько у меня SBER?» или «Какая моя позиция по SBER TQBR?»")
        if (Action.INCOME in enabled) append("\nКалендарь и доходы используют сохранённые данные. /dividends при необходимости обновляет портфель.")
    }
}
