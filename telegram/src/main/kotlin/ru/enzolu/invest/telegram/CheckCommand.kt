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
        return renderer.render(check(request.copy(expected = expected)))
    }

    private companion object {
        const val USAGE = "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }
}
