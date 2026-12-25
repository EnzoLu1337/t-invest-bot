package ru.enzolu.invest.telegram

import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewRequest
import ru.enzolu.invest.domain.review.ReviewRunStatus
import ru.enzolu.invest.digest.check.CheckRequest
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.telegram.api.Button
import ru.enzolu.invest.telegram.api.Markup
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

class ReviewCommand(
    private val start: (ReviewRequest) -> PortfolioReviewReport,
    private val clock: Clock,
    private val latest: () -> PortfolioReviewReport? = { null },
    private val accountResolver: (Long, String) -> String? = { _, _ -> null },
) {
    private data class PendingCheck(
        val request: CheckRequest, val expiresAt: Instant, val runId: Long, val accountRef: String,
    )
    private val checks = linkedMapOf<String, PendingCheck>()

    private fun saved(): String = latest()?.let(::render) ?: "Ревью ещё не запускалось."

    fun run(args: String): String {
        if (args.trim() == "latest") return saved()
        val request = parse(args) ?: return USAGE
        val current = latest()?.takeIf { it.status == ReviewRunStatus.RUNNING }
        return render(current ?: start(request))
    }

    fun reply(args: String): Reply {
        if (args.trim() == "latest") return Reply(saved())
        val request = parse(args) ?: return Reply(USAGE)
        val report = latest()?.takeIf { it.status == ReviewRunStatus.RUNNING } ?: start(request)
        val buttons = buildCheckButtons(report)
        return Reply(render(report), buttons.takeIf { it.isNotEmpty() }?.let { Markup.Inline(it.chunked(2)) })
    }

    /** Resolves a short-lived local check target issued from the current review card. */
    fun checkRequest(data: String): CheckRequest? {
        if (!data.startsWith("review:check:")) return null
        val pending = synchronized(checks) { checks.remove(data) } ?: return null
        if (clock.instant() > pending.expiresAt) return null
        val current = accountResolver(pending.runId, pending.accountRef) ?: return null
        return pending.request.takeIf { it.expectedAccount == current }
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
                report.decisions.forEach { decision ->
                    val code = codes[decision.instrumentRef] ?: decision.instrumentRef
                    append("\n• ").append(decision.action.name).append(" ").append(escapeHtml(code))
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
                    val checkSide = when (decision.action) {
                        ReviewAction.BUY -> "buy"
                        ReviewAction.SELL -> "sell"
                        else -> null
                    }
                    if (checkSide != null) append("\n  Проверка без заявки: /check $checkSide ${escapeHtml(code)} 1")
                }
            } else if (report.status == ReviewRunStatus.SUCCEEDED) {
                append("\n\nИИ не предложил отдельных действий по портфелю.")
            }
            append("\n\nПроверка только расчётная. Заявки брокеру не отправляются.")
        }
        return text
    }

    private fun buildCheckButtons(report: PortfolioReviewReport): List<Button> {
        if (report.status != ReviewRunStatus.SUCCEEDED) return emptyList()
        val candidates = report.candidates.associateBy { it.accountRef to it.instrumentRef }
        return report.decisions.flatMap { decision ->
            when (decision.action) {
                ReviewAction.BUY -> listOfNotNull(checkButton(report.runId, "BUY", decision, decision.instrumentRef, candidates))
                ReviewAction.SELL -> listOfNotNull(checkButton(report.runId, "SELL", decision, decision.instrumentRef, candidates))
                ReviewAction.REPLACE -> listOfNotNull(
                    checkButton(report.runId, "SELL", decision, decision.instrumentRef, candidates, "Проверить выход"),
                    decision.replacementInstrumentRef?.let {
                        checkButton(report.runId, "BUY", decision, it, candidates, "Проверить вход")
                    },
                )
                else -> emptyList<Button>()
            }
        }.take(6)
    }

    private fun checkButton(
        runId: Long,
        side: String,
        decision: ru.enzolu.invest.domain.digest.ReviewDecision,
        instrumentRef: String,
        candidates: Map<Pair<String, String>, ru.enzolu.invest.domain.review.ReviewCandidate>,
        label: String = "Проверить $side",
    ): Button? {
        val candidate = candidates[decision.accountRef to instrumentRef] ?: return null
        if (candidate.accountRef != decision.accountRef) return null
        val account = accountResolver(runId, decision.accountRef) ?: return null
        val lots = candidate.attributes["proposedLots"]?.toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: 1
        val price = candidate.attributes["checkPrice"]?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
        val request = CheckRequest(
            side = if (side == "BUY") TradeSide.BUY else TradeSide.SELL,
            ticker = candidate.code,
            lots = lots,
            price = price,
            expectedAccount = account,
        )
        val key = "review:check:${UUID.randomUUID()}"
        synchronized(checks) {
            checks[key] = PendingCheck(request, clock.instant().plus(Duration.ofMinutes(10)), runId, decision.accountRef)
            while (checks.size > 12) checks.remove(checks.keys.first())
        }
        return Button(label, key)
    }

    private fun escapeHtml(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private companion object {
        const val USAGE = "/review latest · /review [news|no-news] [candidates|no-candidates] [account A1]"
    }
}
