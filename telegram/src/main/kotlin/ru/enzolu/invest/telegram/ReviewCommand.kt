package ru.enzolu.invest.telegram

import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.digest.check.ReviewCheckRegistry
import ru.enzolu.invest.digest.check.ReviewCheckBinding
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup
import java.time.Clock

class ReviewCommand(
    private val start: (ReviewRequest) -> PortfolioReviewReport,
    private val clock: Clock,
    private val latest: () -> PortfolioReviewReport? = { null },
    accountResolver: (Long, String, String) -> ReviewCheckBinding? = { _, _, _ -> null },
) {
    private val checks = ReviewCheckRegistry(clock, accountResolver)

    private fun saved(): String = latest()?.let(::render) ?: "Ревью ещё не запускалось."

    fun run(args: String): String {
        if (args.trim() == "latest") return saved()
        val request = parse(args) ?: return USAGE
        val current = latest()?.takeIf { it.status == ReviewRunStatus.RUNNING }
        return render(current ?: start(request))
    }

    fun reply(args: String): Reply {
        val report = if (args.trim() == "latest") {
            latest() ?: return Reply("Ревью ещё не запускалось.")
        } else {
            val request = parse(args) ?: return Reply(USAGE)
            latest()?.takeIf { it.status == ReviewRunStatus.RUNNING } ?: start(request)
        }
        val buttons = checks.issue(report).map { Button(it.label, "review:check:${it.token}") }
        val expected = report.decisions.sumOf { decision ->
            when (decision.action) {
                ReviewAction.REPLACE -> 2L
                ReviewAction.BUY, ReviewAction.SELL -> 1L
                else -> 0L
            }
        }
        val hint = if (buttons.size < expected) {
            "\nПроверка части решений недоступна. Откройте свежее ревью через /review."
        } else ""
        return Reply(render(report) + hint, buttons.takeIf { it.isNotEmpty() }?.let { Markup.Inline(it.chunked(1)) })
    }

    /** Resolves a short-lived local check target issued from the current review card. */
    fun checkRequest(data: String): CheckRequest? {
        if (!data.startsWith("review:check:")) return null
        return checks.take(data.removePrefix("review:check:"))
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
            val display = report.display
            append("<b>").append(display.title).append("</b>\n")
            append(escapeHtml(display.summary(report.attempt)))
            report.gaps.take(3).forEach { append("\n⚠️ ").append(escapeHtml(it)) }
            if (report.reminders.isNotEmpty()) {
                append("\n\n<b>Что проверить по облигациям</b>")
                report.reminders.forEach { append("\n• ").append(escapeHtml(it)) }
            }
            val codes = report.candidates.associate { it.instrumentRef to it.code }
            if (report.status == ReviewRunStatus.SUCCEEDED) report.analysis?.let { analysis ->
                if (analysis.headline.isNotEmpty()) append("\n\n<b>Выводы</b>")
                analysis.headline.forEach { append("\n• ").append(escapeHtml(it.text)) }
                if (analysis.changes.isNotEmpty()) append("\n\n<b>Изменения</b>")
                analysis.changes.forEach { append("\n• ").append(escapeHtml(it.text)) }
                if (analysis.watch.isNotEmpty()) append("\n\n<b>На что смотреть</b>")
                analysis.watch.forEach { entry ->
                    append("\n• ").append(escapeHtml(codes[entry.instrumentRef] ?: "Наблюдение"))
                    append(" · ").append(escapeHtml(entry.reason.text))
                    append("\n  Контраргумент — ").append(escapeHtml(entry.counterArgument.text))
                    append("\n  Что проверить — ").append(escapeHtml(entry.uncertainty.text))
                }
            }
            if (report.decisions.isNotEmpty()) {
                append("\n\n<b>Решения</b>")
                report.decisions.forEachIndexed { index, decision ->
                    val code = codes[decision.instrumentRef] ?: decision.instrumentRef
                    append("\n• ").append(display.actionLabels[index]).append(" · ").append(escapeHtml(code))
                    append("\n  Счёт: ").append(escapeHtml(decision.accountRef))
                    append("\n  Причина: ").append(escapeHtml(decision.reason.text))
                    append("\n  Контраргумент: ").append(escapeHtml(decision.counterArgument.text))
                    append("\n  Неопределённость: ").append(escapeHtml(decision.uncertainty.text))
                    val cited = (decision.reason.evidence + decision.counterArgument.evidence + decision.uncertainty.evidence).toSet()
                    val candidateEvidence = report.candidates
                        .filter { it.accountRef == decision.accountRef &&
                            (it.instrumentRef == decision.instrumentRef || it.instrumentRef == decision.replacementInstrumentRef) }
                        .flatMap { it.evidence }
                    val coverage = (report.evidence + candidateEvidence).filter { it.id in cited }.map { it.coverage }.let { states ->
                        when {
                            states.any { it == ru.enzolu.invest.domain.review.ReviewCoverage.UNAVAILABLE } -> "недоступны"
                            states.any { it == ru.enzolu.invest.domain.review.ReviewCoverage.PARTIAL } -> "частичные"
                            states.isNotEmpty() -> "проверены"
                            else -> "недоступны"
                        }
                    }
                    append("\n  Доказательства: ").append(coverage)
                    if (decision.action == ReviewAction.REPLACE) {
                        append(" → ").append(escapeHtml(codes[decision.replacementInstrumentRef] ?: decision.replacementInstrumentRef.orEmpty()))
                    }

                }
            } else if (report.status == ReviewRunStatus.SUCCEEDED) {
                append("\n\nИИ не предложил отдельных действий по портфелю.")
            }
            append("\n\nПроверка только расчётная. Заявки брокеру не отправляются.")
        }
        return text
    }

    private fun escapeHtml(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private companion object {
        const val USAGE = "/review latest · /review [news|no-news] [candidates|no-candidates] [account A1]"
    }
}
