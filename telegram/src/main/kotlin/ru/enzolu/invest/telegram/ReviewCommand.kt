package ru.enzolu.invest.telegram

import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewRequest
import java.time.Clock

class ReviewCommand(
    private val start: (ReviewRequest) -> PortfolioReviewReport,
    private val clock: Clock,
) {
    fun run(args: String): String {
        val request = parse(args) ?: return USAGE
        return render(start(request))
    }

    private fun parse(args: String): ReviewRequest? {
        val tokens = args.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        var news = true
        var candidates = true
        val accounts = linkedSetOf<String>()
        var index = 0
        while (index < tokens.size) {
            when (tokens[index].lowercase()) {
                "news" -> news = true
                "no-news" -> news = false
                "candidates" -> candidates = true
                "no-candidates" -> candidates = false
                "account" -> {
                    val value = tokens.getOrNull(++index)?.takeIf { it.matches(Regex("[A-Za-z0-9._-]{1,32}")) }
                        ?: return null
                    accounts += value
                }
                else -> return null
            }
            index++
        }
        return runCatching { ReviewRequest(clock.instant(), accounts, news, candidates) }.getOrNull()
    }

    private fun render(report: PortfolioReviewReport): String {
        val text = buildString {
            append("<b>Ревью портфеля</b> · ").append(report.status.name)
            append("\nПокрытие данных: ").append(report.coverage.name)
            report.blockedReason?.let { append("\nПричина: ").append(escapeHtml(it)) }
            report.gaps.take(3).forEach { append("\n⚠️ ").append(escapeHtml(it)) }
            if (report.decisions.isNotEmpty()) {
                append("\n\n<b>Решения</b>")
                val codes = report.candidates.associate { it.instrumentRef to it.code }
                report.decisions.forEach { decision ->
                    val code = codes[decision.instrumentRef] ?: decision.instrumentRef
                    append("\n• ").append(decision.action.name).append(" ").append(escapeHtml(code))
                    if (decision.action == ReviewAction.REPLACE) {
                        append(" → ").append(escapeHtml(codes[decision.replacementInstrumentRef] ?: decision.replacementInstrumentRef.orEmpty()))
                    }
                    val checkSide = when (decision.action) {
                        ReviewAction.BUY -> "buy"
                        ReviewAction.SELL -> "sell"
                        else -> null
                    }
                    if (checkSide != null) append("\n  Проверка без заявки: /check $checkSide ${escapeHtml(code)} 1")
                }
            } else if (report.status.name == "SUCCEEDED") append("\nРешений, прошедших локальную проверку, нет.")
            append("\n\nПроверка только расчётная. Заявки брокеру не отправляются.")
        }
        return text
    }

    private fun escapeHtml(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private companion object {
        const val USAGE = "/review [news|no-news] [candidates|no-candidates] [account A1]"
    }
}
