package ru.enzolu.invest.assistant

import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.port.*

data class Query(val topic: Topic, val instrument: String? = null, val days: Int = 30)
data class Finding(val html: String, val signals: Set<Signal>)

class Assistant(
    private val memory: DialogueMemory,
    private val read: (Query) -> Finding,
    private val model: Explainer? = null,
    private val router: ToolRouter? = null,
) {
    // Private poller serializes questions. Cache only the exact anonymous explanation input.
    private val cache = linkedMapOf<Explanation, Pair<Long, ExplanationResult.Text>>()

    fun ask(text: String, deep: Boolean): String {
        if (text.isBlank() || text.length > 1000 || "://" in text || '/' in text) return HELP
        val words = text.lowercase().replace('ё', 'е')
        if (write.containsMatchIn(words)) return "Могу только читать данные. Для проверки сделки используйте /check."
        val history by lazy { memory.recent() }
        val topics = intents.filterValues { it.containsMatchIn(words) }.keys.toMutableSet()
        if (Topic.PORTFOLIO in topics && !bondDetail.containsMatchIn(words)) topics.remove(Topic.BOND)
        val codes = symbols(text)
        val follow = followUp.containsMatchIn(words)
        if (topics.isEmpty() && follow) topics.addAll(history.lastOrNull()?.topics.orEmpty())
        if (topics.isEmpty() && codes.isNotEmpty() && follow) topics += Topic.POSITION
        if (topics.isEmpty() && router != null) {
            val route = try { router.route(text, topics.toSet()) } catch (_: Exception) { ToolRoute(ToolRouteStatus.UNAVAILABLE) }
            when (route.status) {
                ToolRouteStatus.SELECTED -> if (route.topics.isNotEmpty()) topics += route.topics
                ToolRouteStatus.UNCERTAIN -> return CLARIFY
                ToolRouteStatus.UNAVAILABLE -> Unit
            }
        }
        if (topics.isEmpty()) return HELP
        if (Topic.RESEARCH in topics && codes.size > 1) return "Для поиска новостей укажите один тикер."
        val period = periodDays.find(words)?.groupValues?.get(1)
        val days = if (period == null) 30 else period.toIntOrNull()?.takeIf { it in 1..30 }
            ?: return "Укажите срок от 1 до 30 дней."
        val instruments = if (topics.none { it in scoped }) emptyList() else codes.ifEmpty {
            if (follow) listOfNotNull(history.lastOrNull()?.instrument) else emptyList()
        }
        if (topics.any { it in scoped } && instruments.isEmpty()) return "Уточните тикер и при необходимости класс, например SBER TQBR."
        val plan = topics.flatMap { topic ->
            if (topic in scoped) instruments.map { Query(topic, it, days) }
            else if (topic == Topic.RESEARCH) listOf(Query(topic, codes.singleOrNull(), days))
            else listOf(Query(topic, days = days))
        }.distinct()
        val findings = plan.take(MAX_CALLS).map { query ->
            try { read(query) } catch (_: Exception) {
                Finding("Не удалось получить часть данных.", setOf(Signal.MISSING))
            }
        }
        val signals = findings.flatMapTo(mutableSetOf()) { it.signals }
        if (plan.size > MAX_CALLS) signals += Signal.INCOMPLETE
        val focus = when {
            "сравн" in words -> Focus.COMPARE
            "риск" in words -> Focus.RISK
            "доходност" in words -> Focus.YIELD
            "ставк" in words -> Focus.RATE
            else -> Focus.INTERPRET
        }
        val explanation = if ((deep || explain.containsMatchIn(words)) &&
            signals.any { it != Signal.MISSING && it != Signal.AMBIGUOUS }) {
            explain(Explanation(topics, signals, deep, focus))
        } else ""
        val subject = instruments.singleOrNull()?.takeUnless { Signal.MISSING in signals || Signal.AMBIGUOUS in signals }
        memory.append(Dialogue(topics, subject, signals))
        return buildString {
            append(findings.joinToString("\n\n") { it.html })
            if (plan.size > MAX_CALLS) append("\nЛимит 12 запросов. Пропущено ещё ${plan.size - MAX_CALLS}.")
            append(explanation)
        }
    }

    private fun explain(request: Explanation): String {
        val hit = cache[request]?.takeIf { System.nanoTime() - it.first < 600_000_000_000L }
        val result = hit?.second ?: try {
            model?.explain(request)?.also {
                if (it is ExplanationResult.Text) {
                    if (cache.size >= 24) cache.remove(cache.keys.first())
                    cache[request] = System.nanoTime() to it
                }
            }
        } catch (_: Exception) { ExplanationResult.Failure.UNAVAILABLE }
        return "\n\n" + when (result) {
            null -> "Разбор ИИ отключён. Показаны данные без обращения к модели."
            is ExplanationResult.Text -> "<b>Пояснение ИИ${if (hit == null) "" else " · из кэша"}</b>\n" + escapeHtml(result.value)
            ExplanationResult.Failure.LIMIT -> "Суточный лимит ИИ исчерпан. Подробнее /cost"
            ExplanationResult.Failure.REFUSED -> "Провайдер отклонил запрос. Подробнее /cost"
            ExplanationResult.Failure.UNAVAILABLE -> "Пояснение ИИ недоступно."
        }
    }

    private fun symbols(text: String): List<String> {
        val result = mutableListOf<String>()
        for (match in ticker.findAll(text.uppercase())) {
            val value = match.value
            if (value in setOf("YTM", "USD", "RUB", "EUR", "CNY", "IMOEX", "RGBI", "MOEX")) continue
            if (board.matches(value) && result.isNotEmpty()) {
                result[result.lastIndex] += " $value"
            } else result += value
        }
        return result.distinct()
    }

    private companion object {
        const val MAX_CALLS = 12
        const val HELP = "Спросите «Какая цена SBER?», «Что в портфеле?» или «События на 7 дней». Для разбора используйте /deep и вопрос."
        const val CLARIFY = "Уточните, что показать: портфель, рынок, календарь, рекомендации или конкретный тикер."
        val scoped = setOf(Topic.POSITION, Topic.QUOTE, Topic.BOND, Topic.THESIS)
        val ticker = Regex("""(?<![\p{L}\d._@-])[A-Z][A-Z0-9._@-]{1,23}(?![\p{L}\d._@-])""")
        val board = Regex("""TQ[A-Z0-9]{2}|SPB[A-Z0-9]*""")
        val periodDays = Regex("""([+-]?\d+(?:[.,]\d+)?)\s*(?:дн|ден|сут)""")
        val write = Regex("""\b(?:купи|продай|переведи|выстав\w*|удали|добавь|отмени|отправь)\b""")
        val followUp = Regex("""^а\s|\b(?:нему|ней|его|ее|ним|них|это|подробнее|почему)\b""")
        val explain = Regex("""объясн|поясн|почему|сравн|риск|разбер|влия|подробнее""")
        val bondDetail = Regex("""облигац|купон|дюрац|офз|ytm""")
        val intents = mapOf(
            Topic.PORTFOLIO to Regex("портфел|распределен|лимит|политик|нарушен|концентрац"),
            Topic.POSITION to Regex("позици|сколько у меня"),
            Topic.QUOTE to Regex("сколько\\s+стоит|цен[ауые]|котиров"),
            Topic.BOND to Regex("облигац|доходност|купон|дюрац|офз|ytm"),
            Topic.MARKET to Regex("рынок|рынк|рыноч|индекс|imoex|rgbi|ставк|курс"),
            Topic.EVENTS to Regex("событи|календар|дивиденд|выплат"),
            Topic.DIGEST to Regex("сводк|дайджест"),
            Topic.RECOMMENDATIONS to Regex("рекомендац"),
            Topic.THESIS to Regex("тезис"),
            Topic.WATCHLIST to Regex("наблюд|вотчлист"),
            Topic.RESEARCH to Regex("новост|публикаци|исследу|сверь"),
            Topic.CANDIDATES to Regex("отбор|кандидат|иде[яи]|приобрест|купить|инвестир|измен\\w*"),
        )
    }
}
