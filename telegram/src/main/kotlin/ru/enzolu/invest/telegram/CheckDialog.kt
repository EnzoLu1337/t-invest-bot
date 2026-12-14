package ru.enzolu.invest.telegram

import java.time.Clock
import java.time.Instant
import java.util.UUID
import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup

data class Reply(val html: String, val markup: Markup? = null)

/** One owner, one serial poller. Only callbacks issued for the current prompt are resolvable. */
internal class CheckDialog(
    private val command: CheckCommand,
    private val clock: Clock,
    private val suggestions: () -> List<String>,
) {
    private enum class Step { SIDE, TICKER, TYPE_TICKER, LOTS, TYPE_LOTS, PRICE, TYPE_PRICE }

    private data class Draft(
        val step: Step = Step.SIDE,
        val side: String = "",
        val ticker: String = "",
        val lots: Int? = null,
        val tickers: List<String> = emptyList(),
    )

    private data class Prompt(val draft: Draft, val expires: Instant, val actions: Map<String, () -> Reply>)
    private var current: Prompt? = null

    fun start() = show(Draft())

    fun clear() { current = null }

    fun cancel(): Reply {
        val active = current != null
        clear()
        return Reply(if (active) "Проверка отменена." else "Нет активной проверки. Начать: /check")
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
        if (expired(prompt)) return Reply("Время проверки истекло. Начните заново: /check")
        val draft = prompt.draft
        return when (draft.step) {
            Step.SIDE -> show(draft, "Выберите покупку или продажу кнопкой.")
            Step.TICKER, Step.TYPE_TICKER -> {
                val ticker = CheckParser.ticker(input)?.takeIf { it.length <= 64 }
                    ?: return show(draft, "Введите один тикер латиницей, например SBER.")
                show(draft.copy(step = Step.LOTS, ticker = ticker))
            }
            Step.LOTS, Step.TYPE_LOTS -> {
                val lots = CheckParser.lots(input) ?: return show(draft, "Введите целое положительное число лотов.")
                show(draft.copy(step = Step.PRICE, lots = lots))
            }
            Step.PRICE, Step.TYPE_PRICE -> {
                val price = CheckParser.price(input.replace(',', '.'))
                    ?: return show(draft, "Введите положительную цену, например 98,50.")
                finish(draft, price.toPlainString())
            }
        }
    }

    private fun finish(draft: Draft, price: String? = null): Reply {
        clear()
        val args = listOfNotNull(draft.side, draft.ticker, draft.lots?.toString(), price).joinToString(" ")
        return Reply(command.run(args))
    }

    private fun chooseSide(side: String): Reply {
        val tickers = try {
            suggestions().mapNotNull(CheckParser::ticker).filter { it.length <= 64 }.distinct().take(6)
        } catch (e: RuntimeException) {
            log.warn("Stored ticker suggestions unavailable: {}", e.javaClass.simpleName)
            emptyList()
        }
        return show(Draft(Step.TICKER, side, tickers = tickers))
    }

    private fun back(draft: Draft) = when (draft.step) {
        Step.SIDE -> error("No previous step")
        Step.TICKER -> Draft()
        Step.TYPE_TICKER, Step.LOTS -> draft.copy(step = Step.TICKER, ticker = "")
        Step.TYPE_LOTS, Step.PRICE -> draft.copy(step = Step.LOTS, lots = null)
        Step.TYPE_PRICE -> draft.copy(step = Step.PRICE)
    }

    private fun show(draft: Draft, correction: String? = null): Reply {
        val token = UUID.randomUUID()
        val actions = mutableMapOf<String, () -> Reply>()
        val rows = mutableListOf<List<Button>>()
        fun button(label: String, action: () -> Reply): Button {
            val key = "c1:$token:${actions.size}"
            actions[key] = action
            return Button(label, key)
        }
        val question = when (draft.step) {
            Step.SIDE -> {
                rows += listOf(button("Покупка") { chooseSide("buy") }, button("Продажа") { chooseSide("sell") })
                "Какую операцию проверить? Это расчёт без выставления заявки."
            }
            Step.TICKER, Step.TYPE_TICKER -> {
                if (draft.step == Step.TICKER && draft.tickers.isNotEmpty()) {
                    rows += draft.tickers.map { ticker ->
                        button(ticker) { show(draft.copy(step = Step.LOTS, ticker = ticker)) }
                    }.chunked(2)
                    rows += listOf(button("Другой тикер") { show(draft.copy(step = Step.TYPE_TICKER)) })
                    "Выберите бумагу из сохранённых позиций или введите тикер."
                } else "Введите тикер, например SBER."
            }
            Step.LOTS, Step.TYPE_LOTS -> {
                if (draft.step == Step.LOTS) {
                    rows += listOf(1, 5, 10, 20).map { lots ->
                        button(lots.toString()) { show(draft.copy(step = Step.PRICE, lots = lots)) }
                    }
                    rows += listOf(button("Другое количество") { show(draft.copy(step = Step.TYPE_LOTS)) })
                }
                "Сколько лотов? Введите целое число лотов, не штук."
            }
            Step.PRICE, Step.TYPE_PRICE -> {
                if (draft.step == Step.PRICE) {
                    rows += listOf(button("Последняя цена") { finish(draft) },
                        button("Указать цену") { show(draft.copy(step = Step.TYPE_PRICE)) })
                }
                val prompt = if (draft.step == Step.PRICE) "По какой цене рассчитать?" else "Введите цену."
                "$prompt Для облигаций укажите процент от номинала, для остальных бумаг цену за штуку в валюте инструмента."
            }
        }
        rows += buildList<Button> {
            if (draft.step != Step.SIDE) add(button("Назад") { show(back(draft)) })
            add(button("Отмена", ::cancel))
        }
        val title = when (draft.side) {
            "buy" -> "Покупка"
            "sell" -> "Продажа"
            else -> "Проверка сделки"
        }
        val heading = listOfNotNull(title, draft.ticker.ifEmpty { null }, draft.lots?.let { "лотов: $it" }).joinToString(" · ")
        current = Prompt(draft, clock.instant().plusSeconds(600), actions)
        return Reply(listOfNotNull("<b>$heading</b>", correction, question).joinToString("\n"), Markup.Inline(rows))
    }

    private companion object {
        val log = LoggerFactory.getLogger(CheckDialog::class.java)
    }
}
