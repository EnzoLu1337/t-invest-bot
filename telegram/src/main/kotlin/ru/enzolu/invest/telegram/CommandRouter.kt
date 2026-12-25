package ru.enzolu.invest.telegram

import java.time.Clock
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.UUID
import ru.enzolu.invest.digest.render.ResearchCommand
import ru.enzolu.invest.digest.render.WebMode
import ru.enzolu.invest.digest.check.CheckSuggestion
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

/** The poller authorizes the owner before entering this serial session. */
class CommandRouter(
    private val portfolio: PortfolioCommand,
    private val market: MarketCommand,
    private val check: CheckCommand,
    private val digest: DigestCommand? = null,
    private val corporate: CorporateCommand? = null,
    clock: Clock = Clock.systemUTC(),
    suggestions: () -> List<CheckSuggestion> = { emptyList() },
    private val research: ResearchCommand? = null,
    private val cost: (() -> String)? = null,
    private val assistant: ((String, Boolean) -> String)? = null,
    private val why: ((Int, LocalDate?) -> String)? = null,
    private val evaluation: (() -> String)? = null,
    private val status: (() -> String)? = null,
    private val shadow: ((String) -> String)? = null,
    private val review: ReviewCommand? = null,
) : TelegramHandler {
    private val navigation = Navigation(digest != null, corporate != null, research != null,
        research?.watch != null, research?.canResearchEvents == true, research?.canMonitor == true,
        research?.canReadFundamentals == true, macro = research?.canCompareRates == true,
        webSearch = research?.canSearchMacro == true, cost = cost != null, why = why != null, assistant = assistant != null,
        evaluation = evaluation != null, status = status != null, shadow = shadow != null, review = review != null)
    private val dialog = CheckDialog(check, clock, suggestions)
    private var publications = emptyMap<String, Headline>()
    private var reviews = emptyMap<String, Lazy<String>>()
    override val commands = navigation.commands
    override val checking: Boolean get() = dialog.active

    fun handle(text: String): String = checkNotNull(message(null, text)).html
    fun handle(messageId: Long, text: String): String? = message(messageId, text)?.html

    override fun message(messageId: Long?, text: String, interactive: Boolean): Reply? {
        val input = text.trim()
        if (!input.startsWith('/')) {
            if (!interactive) return Reply(FREE_TEXT)
            navigation.shortcut(input)?.let { return dispatch(it, messageId = messageId) }
            dialog.text(input)?.let { return withCheckButtons(it) }
            return when {
                corporate?.income != null && INCOME_QUESTION.matches(input) -> dispatch(Action.INCOME)
                corporate != null && DIVIDENDS_QUESTION.matches(input) -> {
                    dialog.clear()
                    Reply(corporate.storedDividends(), navigation.related(Action.DIVIDENDS))
                }
                research != null && NEWS_QUESTION.matches(input) -> dispatch(Action.NEWS)
                corporate != null && CALENDAR_QUESTION.matches(input) -> dispatch(Action.CALENDAR)
                assistant != null -> Reply(research?.question(input) ?: assistant.invoke(input, false))
                research != null -> Reply(research.question(input)
                    ?: "Спросите «Сколько у меня SBER?» или «Какая моя позиция по SBER TQBR?» или откройте /help")
                else -> Reply(FREE_TEXT)
            }
        }
        val end = input.indexOfFirst(Char::isWhitespace).takeIf { it >= 0 } ?: input.length
        val token = input.substring(1, end).substringBefore('@').lowercase()
        val action = if (token == "start") {
            if (interactive) Action.MENU else Action.HELP
        } else navigation.command(token) ?: return Reply(UNKNOWN)
        if (!interactive && action.privateOnly) return Reply(UNKNOWN)
        // Preserve the legacy space delimiter for non-corporate commands.
        if (input.getOrNull(end)?.let { it != ' ' } == true &&
            action !in listOf(Action.CALENDAR, Action.DIVIDENDS, Action.INCOME)) return Reply(UNKNOWN)
        return dispatch(action, input.substring(end).trim(), messageId, interactive = interactive)
    }

    private val annualButtons = mapOf(
        "PHOR" to "ФосАгро · по годам",
        "MGNT" to "Магнит · по годам",
        "PLZL" to "Полюс · по годам",
        "GMKN" to "Норникель · 2025",
        "HYDR" to "РусГидро · 2025",
    )

    /** Resolve without doing I/O so the poller can acknowledge before executing the action. */
    override fun callback(queryId: String, data: String): (() -> Reply?)? {
        if (queryId.isBlank() || data.toByteArray().size !in 1..64) return null
        if (data == "news:keyrate" && research?.canSearchRate == true)
            return { dispatch(Action.NEWS, "keyrate", queryId = queryId) }
        if (research?.canReadFinancials == true) {
            if (data == "news:financials:YDEX" || annualButtons.keys.any { data == "news:financials:$it" })
                return { dispatch(Action.NEWS, "financials ${data.substringAfterLast(':')}", queryId = queryId) }
            if (data.startsWith("news:YDEX:")) research.completedRelease(data.removePrefix("news:YDEX:"))?.let {
                return { dispatch(Action.NEWS, "financials YDEX ${it.code}", queryId = queryId) }
            }
        }
        if (data == "news:fundamentals" && research?.canReadFundamentals == true)
            return { dispatch(Action.NEWS, "fundamentals", queryId = queryId) }
        if (data == "news:changes" && research?.canMonitor == true)
            return { dispatch(Action.NEWS, "changes", queryId = queryId) }
        if (data == "news:rates" && research?.canCompareRates == true)
            return { dispatch(Action.NEWS, "rates", queryId = queryId) }
        reviews[data]?.let { review ->
            return {
                dialog.clear()
                Reply(review.value, navigation.related(Action.NEWS))
            }
        }
        if (data.startsWith("review:check:") && review != null) {
            val request = review.checkRequest(data) ?: return { Reply("Проверка устарела. Запустите новое ревью.") }
            return { dialog.review(request) }
        }
        publications[data]?.let { item ->
            return {
                dialog.clear()
                Reply(checkNotNull(research).detail(item), navigation.related(Action.NEWS))
            }
        }
        val target = navigation.target(data)
        if (target != null) return { dispatch(target, queryId = queryId) }
        corporate?.incomeCallback(data)?.let { return it }
        val step = dialog.resolve(data) ?: return null
        return { withCheckButtons(step()) }
    }

    private fun withCheckButtons(reply: Reply): Reply =
        if (reply.markup == null) reply.copy(markup = navigation.related(Action.CHECK)) else reply

    private fun dispatch(
        action: Action,
        args: String = "",
        messageId: Long? = null,
        queryId: String? = null,
        interactive: Boolean = true,
    ): Reply? {
        if (action == Action.CANCEL) return dialog.cancel()
        if (interactive) dialog.clear()
        val html = when (action) {
            Action.MENU -> return Reply("<b>Главное меню</b>\nВыберите действие. Справка: /help · Скрыть клавиатуру: /hide", navigation.keyboard)
            Action.HIDE -> return Reply("Клавиатура скрыта. Вернуть: /menu", Markup.Remove)
            Action.HELP -> return Reply(navigation.help(interactive) + if (corporate?.income != null)
                "\n/income ДД.ММ.ГГГГ ДД.ММ.ГГГГ: обе даты включительно, по Москве. Без дат: с начала года." else "")
            Action.PORTFOLIO -> when (args.lowercase()) {
                "", "now" -> portfolio.run()
                "full" -> return dispatch(Action.PORTFOLIO_DETAILS, interactive = interactive)
                else -> return Reply("/portfolio · обновить\n/portfolio full · подробный отчёт по сохранённым снимкам")
            }
            Action.PORTFOLIO_DETAILS -> portfolio.details()
            Action.DEEP -> return Reply(if (args.isBlank()) "/deep вопрос · например /deep Объясни риски портфеля"
                else checkNotNull(assistant)(args, true))
            Action.MARKET -> market.run()
            Action.CHECK -> {
                if (interactive) return if (args.isBlank()) dialog.start() else withCheckButtons(dialog.manual(args))
                check.run(args)
            }
            Action.INCOME -> {
                val command = checkNotNull(corporate)
                if (command.income != null) {
                    val reply = command.runIncome(args)
                    return if (interactive) reply else reply?.copy(markup = null)
                }
                command.run("/${action.token}", args)
            }
            Action.CALENDAR, Action.DIVIDENDS, Action.DIVIDEND_DETAILS, Action.DIVIDEND_HISTORY ->
                checkNotNull(corporate).run("/${action.token}", args)
            Action.IDEAS -> {
                val command = checkNotNull(research)
                val ideas = command.shareIdeas
                if (args == "ai" && ideas != null) return Reply(try {
                    ideas.ai()
                } catch (_: Exception) {
                    "Разбор идей временно недоступен."
                })
                val manual = checkNotNull(command.watch).ideas()
                if (ideas == null) manual
                else if (args.isNotBlank() && args != "screen") "/ideas · список и отбор за неделю\n/ideas screen · запустить отбор\n/ideas ai · тезисы ИИ"
                else {
                    val screen = try { ideas.report(start = args == "screen") }
                        catch (_: Exception) { "Отбор бумаг временно недоступен." }
                    "$screen\n\nЗапуск отбора · /ideas screen\nТезисы ИИ · /ideas ai\n\n$manual"
                }
            }
            Action.REVIEW -> return checkNotNull(review).reply(args).let { reply ->
                reply.copy(markup = reply.markup ?: navigation.related(action))
            }
            Action.WATCH -> return Reply(checkNotNull(research?.watch).watch(args))
            Action.UNWATCH -> return Reply(checkNotNull(research?.watch).unwatch(args))
            Action.NEWS -> {
                val command = checkNotNull(research)
                if (args == "fundamentals" && command.canReadFundamentals)
                    return Reply(command.fundamentals(), navigation.related(action))
                if (args == "changes" && command.canMonitor) return Reply(command.financialChanges(), navigation.related(action))
                if (args == "events" && command.canResearchEvents) return Reply(command.events(), navigation.related(action))
                if (args == "web" && command.canCompareRates) return Reply(command.web(false), navigation.related(action))
                if (args == "web index" && command.canCompareRates)
                    return Reply(command.web(false, WebMode.INDEX), navigation.related(action))
                if (args == "web fx" && command.canCompareRates)
                    return Reply(command.web(false, WebMode.FX), navigation.related(action))
                if (args == "web search" && command.canSearchMacro) return Reply(command.web(true), navigation.related(action))
                if (args == "keyrate") return Reply(command.keyRate(), navigation.related(action))
                if (args == "macro history" && command.canCompareRates)
                    return Reply(command.macroHistory(), navigation.related(action))
                if (args == "macro" && command.canCompareRates) return Reply(command.macro(), navigation.related(action))
                if (args == "rates" && command.canCompareRates) return Reply(command.rates(), navigation.related(action))
                if (command.canReadFinancials) {
                    val annual = when (args.uppercase()) {
                        "FINANCIALS MGNT" -> command.magnitFinancials()
                        "FINANCIALS PHOR" -> command.financials()
                        "FINANCIALS PLZL" -> command.polyusFinancials()
                        "FINANCIALS GMKN" -> command.nornickelFinancials()
                        "FINANCIALS HYDR" -> command.rusHydroFinancials()
                        else -> null
                    }
                    if (annual != null) return Reply(annual, navigation.related(action))
                    val latest = args.equals("financials YDEX", ignoreCase = true)
                    val release = if (args.startsWith("financials YDEX ", ignoreCase = true))
                        command.completedRelease(args.substring("financials YDEX ".length).uppercase()) else null
                    if (latest || release != null) {
                        val result = command.yandexFinancials(release)
                        val buttons = result.alternatives.map {
                            Button("${it.numeral} кв. ${it.year}", "news:YDEX:${it.code}")
                        }
                        return Reply(result.html, Markup.Inline(buttons.chunked(2) + navigation.related(action).rows))
                    }
                }
                if (args.isNotBlank()) return Reply("Мосбиржа и Банк России · /news" +
                    (if (command.canReadFundamentals) "\nПоказатели акций · /news fundamentals" else "") +
                    (if (command.canCompareRates) "\nСтавка и курсы · /news macro\nИстория ИПЦ и ОФЗ · /news macro history\nИнтерфакс · /news web\nПроверка IMOEX · /news web index\nПроверка курсов ЦБ · /news web fx" else "") +
                    (if (command.canSearchMacro) "\nПоиск через OmniRoute · /news web search" else "") +
                    (if (command.canMonitor) "\nИзменения в отчётах · /news changes" else "") +
                    (if (command.canResearchEvents) "\nПо событиям в портфеле · /news events" else "") +
                    (if (command.canReadFinancials) annualButtons.keys.joinToString("") { "\nГодовые показатели · /news financials $it" } +
                        "\nКвартальные показатели · /news financials YDEX" else ""))
                val report = command.report()
                publications = report.items.associateBy { "news:${it.id}:${it.publishedAt.epochSecond}" }
                val reviewButtons = mutableListOf<Button>()
                reviews = buildMap {
                    fun offer(prefix: String, label: String, review: Lazy<String>?) {
                        if (review == null) return
                        val key = "$prefix:${UUID.randomUUID()}"
                        put(key, review)
                        reviewButtons += Button(label, key)
                    }
                    offer("events", "По событиям", report.eventReview)
                    offer("macro", "Ставка и курсы", report.macroReview)
                    offer("moves", "Сверить за день движения", report.movementReview)
                }
                val buttons = publications.keys.mapIndexed { index, key -> Button("Текст ${index + 1}", key) }
                val actions = buildList {
                    addAll(reviewButtons)
                    if (command.canReadFundamentals) add(Button("Показатели акций", "news:fundamentals"))
                    if (command.canMonitor) add(Button("Изменения в отчётах", "news:changes"))
                    if (command.canCompareRates) add(Button("Сверить курсы", "news:rates"))
                    if (command.canReadFinancials) {
                        annualButtons.forEach { (ticker, label) -> add(Button(label, "news:financials:$ticker")) }
                        add(Button("Яндекс · по кварталам", "news:financials:YDEX"))
                    }
                    if (command.canSearchRate) add(Button("Ставка ЦБ · ИИ", "news:keyrate"))
                }.chunked(2)
                return Reply(report.html, Markup.Inline(buttons.chunked(3) + actions + navigation.related(action).rows))
            }
            Action.POSITION -> return Reply(checkNotNull(research).position(args))
            Action.WHY -> {
                val usage = Reply("Укажите номер разбора, например /why 1 или /why 1 08.12.2026")
                val tokens = args.split(' ')
                if (tokens.size !in 1..2 || tokens.first() !in listOf("1", "2", "3", "4", "5", "6")) return usage
                val date = try {
                    tokens.getOrNull(1)?.let {
                        LocalDate.parse(it, DateTimeFormatter.ofPattern("dd.MM.uuuu").withResolverStyle(ResolverStyle.STRICT))
                    }
                } catch (_: DateTimeParseException) {
                    return usage
                }
                if (date != null && date.year !in 1..9999) return usage
                return Reply(checkNotNull(why).invoke(tokens.first().toInt(), date))
            }
            Action.COST -> return Reply(if (args.isBlank()) checkNotNull(cost).invoke() else "Использование /cost")
            Action.EVALUATION -> return Reply(if (args.isBlank()) checkNotNull(evaluation).invoke() else "Использование /evaluation")
            Action.STATUS -> return Reply(if (args.isBlank()) checkNotNull(status).invoke() else "Использование /status")
            Action.SHADOW -> return Reply(checkNotNull(shadow).invoke(args))
            Action.DIGEST -> {
                val command = checkNotNull(digest)
                if (args == "debug") return if (interactive) Reply(command.debug()) else Reply(UNKNOWN)
                val status = when {
                    queryId != null -> command.callback(queryId)
                    messageId != null -> command.run(messageId, args, interactive)
                    else -> "Запустите /digest сообщением в Telegram"
                }
                return status?.let { Reply(it) }
            }
            Action.CANCEL -> error("Cancel handled before clearing the draft")
        }
        return Reply(html, if (interactive) navigation.related(action) else null)
    }

    private companion object {
        val INCOME_QUESTION = Regex("(?:сколько я заработал|какой у меня доход|мои доходы)\\s*[?]", RegexOption.IGNORE_CASE)
        val DIVIDENDS_QUESTION = Regex("(?:какие у меня дивиденды|сколько дивидендов я получил|мои дивиденды)\\s*[?]", RegexOption.IGNORE_CASE)
        val NEWS_QUESTION = Regex("(?:какие новости|что нового на рынке|что произошло на рынке)\\s*[?]", RegexOption.IGNORE_CASE)
        val CALENDAR_QUESTION = Regex("(?:какие события|что по купонам|что по облигациям)\\s*[?]", RegexOption.IGNORE_CASE)
        const val UNKNOWN = "Неизвестная команда. Список команд: /help"
        const val FREE_TEXT = "Вопросы свободным текстом пока не поддерживаются. Список команд: /help"
    }
}
