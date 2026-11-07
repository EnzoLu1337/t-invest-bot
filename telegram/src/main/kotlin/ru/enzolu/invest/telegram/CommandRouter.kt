package ru.enzolu.invest.telegram

/** Maps an incoming text to an HTML reply. Commands may carry a `@botname` suffix and arguments. */
class CommandRouter(
    private val portfolio: PortfolioCommand,
    private val market: MarketCommand,
) {

    fun handle(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return FREE_TEXT
        return when (trimmed.substringBefore(' ').substringBefore('@').lowercase()) {
            "/start", "/help" -> HELP
            "/portfolio" -> portfolio.run()
            "/market" -> market.run()
            else -> UNKNOWN
        }
    }

    private companion object {
        val HELP = """
            <b>Команды</b>
            /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
            /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
            /help — эта справка
        """.trimIndent()
        const val UNKNOWN = "Неизвестная команда. Список команд: /help"
        const val FREE_TEXT = "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
