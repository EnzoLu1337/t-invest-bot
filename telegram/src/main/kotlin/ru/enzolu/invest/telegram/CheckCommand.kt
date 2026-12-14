package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckResult
import ru.enzolu.invest.digest.check.CheckSuggestion

class CheckCommand(
    private val check: (CheckRequest) -> CheckResult,
    private val renderer: CheckRenderer,
) {
    fun run(args: String, expected: CheckSuggestion? = null): String {
        val request = CheckParser.parse(args) ?: return USAGE
        return renderer.render(evaluate(request.copy(expected = expected)))
    }

    internal fun evaluate(request: CheckRequest) = check(request)
    internal fun render(result: CheckResult, details: Boolean = false) =
        if (result is CheckResult.Done && !details) renderer.summary(result) else renderer.render(result)

    internal companion object {
        const val USAGE = "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }
}
