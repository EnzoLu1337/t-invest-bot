package ru.enzolu.invest.telegram

import java.time.Clock
import java.time.Instant
import java.util.UUID
import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.digest.check.CheckSuggestion
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckResult
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

data class Reply(val html: String, val markup: Markup? = null, val checkStep: Boolean = false, val newCheck: Boolean = false)

/** One owner, one serial poller. Only callbacks issued for the current prompt are resolvable. */
internal class CheckDialog(
    private val command: CheckCommand,
    private val clock: Clock,
    private val suggestions: () -> List<CheckSuggestion>,
) {
    private enum class Step { SIDE, TICKER, TYPE_TICKER, LOTS, TYPE_LOTS, PRICE, TYPE_PRICE, RESULT }

    private data class Report(val request: CheckRequest, val result: CheckResult.Done, val original: Report? = null)

    private data class Draft(
        val step: Step = Step.SIDE,
        val side: String = "",
        val ticker: String = "",
        val lots: Int? = null,
        val instruments: List<CheckSuggestion> = emptyList(),
        val page: Int = 0,
        val report: Report? = null,
    ) {
        val selected get() = instruments.singleOrNull { it.ticker == ticker }
    }

    private data class Prompt(val draft: Draft, val expires: Instant, val actions: Map<String, () -> Reply>)
    private var current: Prompt? = null

    val active: Boolean get() = current != null

    fun start() = show(Draft()).copy(newCheck = true)

    fun manual(args: String): Reply {
        clear()
        val request = CheckParser.parse(args) ?: return Reply(CheckCommand.USAGE)
        return evaluate(request).copy(newCheck = true)
    }

    fun review(request: CheckRequest): Reply {
        clear()
        return evaluate(request).copy(newCheck = true)
    }

    fun clear() { current = null }

    fun cancel(): Reply {
        val active = current?.draft?.step?.let { it != Step.RESULT } == true
        clear()
        return Reply(if (active) "Проверка отменена." else "Нет активной проверки. Начать: /check", checkStep = active)
    }

    fun resolve(data: String): (() -> Reply)? {
        val prompt = current ?: return null
        if (expired(prompt)) return null
        return prompt.actions[data]
    }

    private fun expired(prompt: Prompt): Boolean {
        if (clock.instant() < prompt.expires) return false
        clear()
        return true
    }

    fun text(input: String): Reply? {
        val prompt = current ?: return null
        if (prompt.draft.step == Step.RESULT) {
            expired(prompt)
            return null
        }
        if (expired(prompt)) return Reply("Время проверки истекло. Начните заново: /check", checkStep = true)
        val draft = prompt.draft
        return when (draft.step) {
            Step.RESULT -> null
            Step.SIDE -> show(draft, "Выберите покупку или продажу кнопкой.")
            Step.TICKER, Step.TYPE_TICKER -> {
                val ticker = CheckParser.ticker(input)?.takeIf { it.length <= 64 }
                    ?: return show(draft, "Введите один тикер латиницей, например SBER.")
                show(draft.copy(step = Step.LOTS, ticker = ticker))
            }
            Step.LOTS, Step.TYPE_LOTS -> {
                val lots = CheckParser.lots(input) ?: return show(draft, "Введите целое положительное число лотов.")
                chooseLots(draft, lots)
            }
            Step.PRICE, Step.TYPE_PRICE -> {
                val price = CheckParser.price(input.replace(',', '.'))
                    ?: return show(draft, "Введите положительную цену, например 98,50.")
                finish(draft, price.toPlainString())
            }
        }
    }

    private fun chooseLots(draft: Draft, lots: Int): Reply = draft.report?.let {
        evaluate(it.request.copy(lots = lots))
    } ?: show(draft.copy(step = Step.PRICE, lots = lots))

    private fun finish(draft: Draft, price: String? = null): Reply {
        val side = if (draft.side == "buy") TradeSide.BUY else TradeSide.SELL
        return evaluate(CheckRequest(side, draft.ticker, checkNotNull(draft.lots), price?.toBigDecimal(),
            draft.selected, draft.report?.request?.expectedAccount))
    }

    private fun evaluate(request: CheckRequest): Reply {
        clear()
        val result = command.evaluate(request)
        if (result !is CheckResult.Done) return Reply(command.render(result), checkStep = true)
        val expected = with(result.instrument) { CheckSuggestion(uid, ticker.uppercase(), type, lot, currency) }
        return report(Report(request.copy(expected = expected, expectedAccount = result.account.brokerAccountId), result))
    }

    private class Buttons {
        private val token = UUID.randomUUID()
        val actions = mutableMapOf<String, () -> Reply>()
        fun button(label: String, action: () -> Reply): Button {
            val key = "c1:$token:${actions.size}"
            actions[key] = action
            return Button(label, key)
        }
    }

    private fun report(view: Report, details: Boolean = false, page: Int = 0): Reply {
        val request = view.request
        val buy = request.side == TradeSide.BUY
        val draft = Draft(Step.RESULT, if (buy) "buy" else "sell", request.ticker, request.lots,
            listOfNotNull(request.expected), report = view)
        val pages = splitMessage(command.render(view.result, details), TELEGRAM_MESSAGE_LIMIT - 64)
        val buttons = Buttons()
        val rows = with(buttons) {
            buildList<List<Button>> {
                if (pages.size > 1) add(buildList {
                    if (page > 0) add(button("← Ранее") { report(view, details, page - 1) })
                    if (page < pages.lastIndex) add(button("Далее →") { report(view, details, page + 1) })
                })
                add(listOf(button("Изменить количество") { show(draft.copy(step = Step.LOTS, lots = null)) },
                    button("Изменить цену") { show(draft.copy(step = Step.PRICE)) }))
                add(buildList {
                    val maximum = view.result.maximum()
                    val lots = maximum?.result?.outcomes?.single()?.lots
                    if (view.original != null) add(button("К запросу") { report(view.original) })
                    else if (maximum != null && lots != null && lots != request.lots) {
                        add(button(if (buy) "Максимум по политике" else "Все полные лоты") {
                            report(Report(request.copy(lots = lots), maximum, view))
                        })
                    }
                    add(button(if (details) "Кратко" else "Подробности") { report(view, !details) })
                })
                add(listOf(button("Новая проверка", ::start), Button(Action.PORTFOLIO.label, Action.PORTFOLIO.callback)))
            }
        }
        current = Prompt(draft, clock.instant().plusSeconds(600), buttons.actions)
        val prefix = if (pages.size > 1) "Страница ${page + 1} из ${pages.size}\n" else ""
        return Reply(prefix + pages[page], Markup.Inline(rows), checkStep = true)
    }

    private fun chooseSide(side: String): Reply {
        val instruments = try {
            suggestions().filter { it.ticker.length <= 64 && CheckParser.ticker(it.ticker) == it.ticker }
        } catch (e: RuntimeException) {
            log.warn("Stored ticker suggestions unavailable: {}", e.javaClass.simpleName)
            emptyList()
        }
        return show(Draft(Step.TICKER, side, instruments = instruments))
    }

    private fun back(draft: Draft) = when (draft.step) {
        Step.SIDE, Step.RESULT -> error("No previous step")
        Step.TICKER -> Draft()
        Step.TYPE_TICKER, Step.LOTS -> draft.copy(step = Step.TICKER, ticker = "")
        Step.TYPE_LOTS, Step.PRICE -> draft.copy(step = Step.LOTS, lots = null)
        Step.TYPE_PRICE -> draft.copy(step = Step.PRICE)
    }

    private fun show(draft: Draft, correction: String? = null): Reply {
        val buttons = Buttons()
        val button = buttons::button
        val rows = mutableListOf<List<Button>>()
        val question = when (draft.step) {
            Step.RESULT -> error("Result is rendered separately")
            Step.SIDE -> {
                rows += listOf(button("Покупка") { chooseSide("buy") }, button("Продажа") { chooseSide("sell") })
                "Какую операцию проверить? Это расчёт без выставления заявки."
            }
            Step.TICKER, Step.TYPE_TICKER -> {
                if (draft.step == Step.TICKER && draft.instruments.isNotEmpty()) {
                    val pages = draft.instruments.chunked(PAGE_SIZE)
                    rows += pages[draft.page].map { instrument ->
                        button(instrument.ticker) { show(draft.copy(step = Step.LOTS, ticker = instrument.ticker)) }
                    }.chunked(2)
                    val paging = buildList {
                        if (draft.page > 0) add(button("← Ранее") { show(draft.copy(page = draft.page - 1)) })
                        if (draft.page < pages.lastIndex) add(button("Далее →") { show(draft.copy(page = draft.page + 1)) })
                    }
                    if (paging.isNotEmpty()) rows += paging
                    rows += listOf(button("Другой тикер") { show(draft.copy(step = Step.TYPE_TICKER)) })
                    val page = if (pages.size > 1) "Страница ${draft.page + 1} из ${pages.size}\n" else ""
                    "${page}Выберите бумагу из сохранённых позиций или введите тикер."
                } else "Введите тикер, например SBER."
            }
            Step.LOTS, Step.TYPE_LOTS -> {
                if (draft.step == Step.LOTS) {
                    rows += listOf(1, 5, 10, 20).map { lots ->
                        button(lots.toString()) { chooseLots(draft, lots) }
                    }
                    rows += listOf(button("Другое количество") { show(draft.copy(step = Step.TYPE_LOTS)) })
                }
                val hint = draft.selected?.let { "По снимку: 1 лот = ${it.lot} шт.\n" }.orEmpty()
                "${hint}Сколько лотов? Введите целое число лотов, не штук."
            }
            Step.PRICE, Step.TYPE_PRICE -> {
                if (draft.step == Step.PRICE) {
                    rows += listOf(button("Последняя цена") { finish(draft) },
                        button("Указать цену") { show(draft.copy(step = Step.TYPE_PRICE)) })
                }
                val prompt = if (draft.step == Step.PRICE) "По какой цене рассчитать?" else "Введите цену."
                val selected = draft.selected
                val units = when (selected?.type) {
                    InstrumentType.BOND -> "Укажите цену в процентах от номинала, без НКД."
                    null -> "Для облигаций укажите процент от номинала, для остальных бумаг — цену за штуку в валюте инструмента."
                    else -> "Цена за штуку в ${selected.currency.code}."
                }
                val pieces = selected?.let { "${checkNotNull(draft.lots).toLong() * it.lot} шт. по данным снимка\n" }.orEmpty()
                "${pieces}$prompt $units"
            }
        }
        rows += buildList<Button> {
            if (draft.step != Step.SIDE) add(button("Назад") {
                if (draft.report != null && draft.step in setOf(Step.LOTS, Step.PRICE)) report(draft.report)
                else show(back(draft))
            })
            add(button("Отмена", ::cancel))
        }
        val title = when (draft.side) {
            "buy" -> "Покупка"
            "sell" -> "Продажа"
            else -> "Проверка сделки"
        }
        val heading = listOfNotNull(title, draft.ticker.ifEmpty { null }, draft.lots?.let { "лотов: $it" }).joinToString(" · ")
        current = Prompt(draft, clock.instant().plusSeconds(600), buttons.actions)
        return Reply(listOfNotNull("<b>$heading</b>", correction, question).joinToString("\n"), Markup.Inline(rows), checkStep = true)
    }

    private companion object {
        const val PAGE_SIZE = 6
        val log = LoggerFactory.getLogger(CheckDialog::class.java)
    }
}
