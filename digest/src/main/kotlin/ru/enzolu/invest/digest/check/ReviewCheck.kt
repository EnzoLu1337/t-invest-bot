package ru.enzolu.invest.digest.check

import java.time.Clock
import java.time.Duration
import java.util.UUID
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCandidate
import ru.enzolu.invest.domain.review.ReviewCheckOption
import java.time.Instant
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.review.PortfolioReviewReport
import ru.enzolu.invest.domain.review.ReviewRunStatus

/** A saved review authorizes only a local calculation on its exact proposal. */
fun PortfolioReviewReport.checkableAt(now: Instant): Boolean =
    status == ReviewRunStatus.SUCCEEDED && !now.isBefore(capturedAt) && now < capturedAt.plus(Duration.ofHours(6))

data class ReviewCheckBinding(
    val account: String, val instrument: CheckSuggestion, val activeAccounts: Set<Long>,
)

private fun ReviewCandidate.reviewCheck(side: TradeSide, binding: ReviewCheckBinding): CheckRequest? {
    val quantity = listOfNotNull(attributes["proposedLots"], attributes["exampleLots"]).singleOrNull()
    val lots = quantity?.toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return null
    val price = attributes["checkPrice"]?.let { raw ->
        raw.toBigDecimalOrNull()?.takeIf { it.signum() > 0 && it.scale() in 0..9 } ?: return null
    }
    if (!code.equals(binding.instrument.ticker, ignoreCase = true)) return null
    return CheckRequest(side, code, lots, price, binding.instrument, binding.account, binding.activeAccounts)
}

/** One use per rendered button. Neither the browser nor the callback supplies trade parameters. */
class ReviewCheckRegistry(
    private val clock: Clock,
    private val resolve: (Long, String, String) -> ReviewCheckBinding?,
) {
    private data class Pending(
        val runId: Long, val decisionId: Int, val leg: String?, val expiresAt: Instant,
        val accountRef: String, val instrumentRef: String, val request: CheckRequest,
    )

    private val pending = linkedMapOf<String, Pending>()

    fun issue(report: PortfolioReviewReport): List<ReviewCheckOption> {
        val now = clock.instant()
        if (!report.checkableAt(now)) return emptyList()
        val expiresAt = minOf(now.plus(Duration.ofMinutes(10)), report.capturedAt.plus(Duration.ofHours(6)))
        return buildList {
            report.decisions.forEachIndexed { index, decision ->
                fun offer(side: TradeSide, ref: String, leg: String? = null) {
                    val candidate = report.candidates.singleOrNull {
                        it.accountRef == decision.accountRef && it.instrumentRef == ref
                    } ?: return
                    val binding = resolve(report.runId, decision.accountRef, ref) ?: return
                    val request = candidate.reviewCheck(side, binding) ?: return
                    val token = UUID.randomUUID().toString()
                    synchronized(pending) {
                        pending[token] = Pending(report.runId, index, leg, expiresAt, decision.accountRef, ref, request)
                        while (pending.size > 128) pending.remove(pending.keys.first())
                    }
                    val example = "exampleLots" in candidate.attributes
                    val action = when (side) {
                        TradeSide.BUY -> if (example) "Пример покупки" else "Проверить покупку"
                        TradeSide.SELL -> if (example) "Пример продажи" else "Проверить продажу"
                    }
                    val label = "$action · ${request.ticker} · ${decision.accountRef} · ${request.lots} лот."
                    add(ReviewCheckOption(token, index, leg, label))
                }
                when (decision.action) {
                    ReviewAction.BUY -> offer(TradeSide.BUY, decision.instrumentRef)
                    ReviewAction.SELL -> offer(TradeSide.SELL, decision.instrumentRef)
                    ReviewAction.REPLACE -> {
                        offer(TradeSide.SELL, decision.instrumentRef, "outgoing")
                        decision.replacementInstrumentRef?.let { offer(TradeSide.BUY, it, "incoming") }
                    }
                    else -> Unit
                }
            }
        }
    }

    fun take(token: String, runId: Long? = null, decisionId: Int? = null, leg: String? = null): CheckRequest? {
        val action = synchronized(pending) { pending.remove(token) } ?: return null
        if (clock.instant() >= action.expiresAt) return null
        if (runId != null && (runId != action.runId || decisionId != action.decisionId || leg != action.leg)) return null
        val current = resolve(action.runId, action.accountRef, action.instrumentRef) ?: return null
        return action.request.takeIf {
            it.expectedAccount == current.account && it.expected == current.instrument && it.expectedAccounts == current.activeAccounts
        }
    }
}
