package ru.enzolu.invest.telegram

/** Maps an incoming text to an HTML reply. Commands may carry a `@botname` suffix and arguments. */
class CommandRouter(
    private val portfolio: PortfolioCommand,
    private val market: MarketCommand,
    private val check: CheckCommand,
) {

    fun handle(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return FREE_TEXT
        val token = trimmed.substringBefore(' ')
        val command = token.substringBefore('@').lowercase()
        val args = trimmed.substringAfter(' ', "").trim()
        return when (command) {
            "/start", "/help" -> HELP
            "/portfolio" -> portfolio.run()
            "/market" -> market.run()
            "/check" -> check.run(args)
            else -> UNKNOWN
        }
    }

    private companion object {
        val HELP = """
                <b>Команды</b>
                /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
                /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
                /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена] — проверить план без выставления заявки
                /help — эта справка
        """.trimIndent()
        const val UNKNOWN = "Неизвестная команда. Список команд: /help"
        const val FREE_TEXT = "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
