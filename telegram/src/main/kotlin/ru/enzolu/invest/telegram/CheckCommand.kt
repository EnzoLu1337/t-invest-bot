package ru.enzolu.invest.telegram

import ru.enzolu.invest.digest.check.CheckParser
import ru.enzolu.invest.digest.check.CheckRenderer
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.CheckResult

class CheckCommand(
    private val check: (CheckRequest) -> CheckResult,
    private val renderer: CheckRenderer,
) {
    fun run(args: String): String {
        val request = CheckParser.parse(args) ?: return USAGE
        return renderer.render(check(request))
    }

    private companion object {
        const val USAGE = "Использование: /check &lt;buy|sell|купить|продать&gt; &lt;ТИКЕР&gt; &lt;лоты&gt; [цена]"
    }
}
