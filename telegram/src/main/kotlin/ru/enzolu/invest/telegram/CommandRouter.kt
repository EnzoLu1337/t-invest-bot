package ru.enzolu.invest.telegram

/** Maps an incoming text to an HTML reply. Commands may carry a `@botname` suffix and arguments. */
class CommandRouter(
    private val portfolio: PortfolioCommand,
    private val market: MarketCommand,
    private val check: CheckCommand,
    private val digest: DigestCommand? = null,
    private val corporate: CorporateCommand? = null,
) {
    private val help = buildString {
        append(HELP)
        if (digest != null) append("\n/digest — получить сводку")
        if (corporate != null) append("\n/calendar: календарь событий\n/dividends: дивиденды\n/income: зачисления с начала года")
    }

    fun handle(text: String): String = checkNotNull(route(null, text))

    fun handle(messageId: Long, text: String): String? = route(messageId, text)

    private fun route(messageId: Long?, text: String): String? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("/")) return FREE_TEXT
        if (corporate != null) {
            val end = trimmed.indexOfFirst(Char::isWhitespace).takeIf { it >= 0 } ?: trimmed.length
            val command = trimmed.substring(0, end).substringBefore('@').lowercase()
            if (command in CORPORATE_TOKENS) return corporate.run(command, trimmed.substring(end).trim())
        }
        val token = trimmed.substringBefore(' ')
        val command = token.substringBefore('@').lowercase()
        val args = trimmed.substringAfter(' ', "").trim()
        return when (command) {
            "/start", "/help" -> help
            "/portfolio" -> portfolio.run()
            "/market" -> market.run()
            "/check" -> check.run(args)
            "/digest" -> if (digest == null) UNKNOWN else if (messageId == null) DIGEST_NEEDS_MESSAGE else digest.run(messageId, args)
            else -> UNKNOWN
        }
    }

    private companion object {
        val CORPORATE_TOKENS = setOf("/calendar", "/dividends", "/income")
        val HELP = """
                <b>Команды</b>
                /portfolio — портфель по данным T-Invest: позиции, структура, доходность, доходы, облигации (сохраняет снимок дня)
                /market — рынок: индексы, ключевая ставка, курсы ЦБ, кривая ОФЗ (данные на последний сбор)
                /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена] — проверить план без выставления заявки
                /help — эта справка
        """.trimIndent()
        const val UNKNOWN = "Неизвестная команда. Список команд: /help"
        const val FREE_TEXT = "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
        const val DIGEST_NEEDS_MESSAGE = "Запустите /digest сообщением в Telegram"
    }
}
