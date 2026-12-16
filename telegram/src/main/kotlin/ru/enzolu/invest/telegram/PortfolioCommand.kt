package ru.enzolu.invest.telegram

import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.port.BrokerException

/**
 * `/portfolio`: live sync (which also stores today's snapshot) with metrics. Any live failure falls back to the last
 * stored snapshots; a failure of the metrics falls back to the plain plan 2 text. A failure of the stored read
 * propagates (the poller answers with its generic error).
 */
class PortfolioCommand(
    private val live: () -> List<AccountSync>,
    private val stored: () -> List<AccountSync>,
    private val analyze: (AccountSync) -> AccountAnalysis,
    private val report: PortfolioReport,
    private val plain: PortfolioRenderer,
) {
    fun details(): String = "Сохранённые снимки\n" + render(stored(), stale = false, details = true)

    fun run(): String {
        var reason: String? = null
        val syncs = try {
            live()
        } catch (e: Exception) {
            // Before the stored read, so a failure there does not hide the live one.
            reason = fallbackReason(e)
            stored()
        }
        val body = render(syncs, stale = reason != null, details = false)
        return if (reason == null) body else "$body\n\nПричина: $reason"
    }

    private fun render(syncs: List<AccountSync>, stale: Boolean, details: Boolean): String =
        try {
            val analyses = syncs.map(analyze)
            if (details) report.render(analyses, stale) else report.compact(analyses, stale)
        } catch (e: Exception) {
            log.error("Portfolio metrics failed, showing the plain portfolio", e)
            plain.render(syncs, stale) + "\n\n" + METRICS_FAILED
        }

    /**
     * Logs a live failure and returns the HTML text after «Причина:». Broker messages are written for the owner and
     * shown escaped; any other exception is our bug or a storage failure whose message may carry SQL or internals, so
     * it stays in the log with its stack trace.
     */
    private fun fallbackReason(e: Exception): String =
        if (e is BrokerException) {
            log.warn("Live portfolio sync failed, showing stored snapshot: {}", e.message)
            escapeHtml(e.message ?: "неизвестна")
        } else {
            log.error("Live portfolio sync failed, showing stored snapshot", e)
            INTERNAL_ERROR
        }

    private companion object {
        val log = LoggerFactory.getLogger(PortfolioCommand::class.java)
        const val INTERNAL_ERROR = "внутренняя ошибка, подробности в логах."
        const val METRICS_FAILED = "Метрики недоступны: $INTERNAL_ERROR"
    }
}
