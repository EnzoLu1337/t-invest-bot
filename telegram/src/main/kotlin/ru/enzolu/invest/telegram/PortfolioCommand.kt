package ru.enzolu.invest.telegram

import org.slf4j.LoggerFactory
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.escapeHtml
import ru.enzolu.invest.domain.port.BrokerException

/** `/portfolio`: live sync (which also stores today's snapshot); the last stored snapshot when T-Invest fails. */
class PortfolioCommand(
    private val live: () -> List<AccountSync>,
    private val stored: () -> List<AccountSync>,
    private val renderer: PortfolioRenderer = PortfolioRenderer(),
) {
    fun run(): String = try {
        renderer.render(live(), stale = false)
    } catch (e: BrokerException) {
        log.warn("Live portfolio sync failed, showing stored snapshot: {}", e.message)
        renderer.render(stored(), stale = true) + "\n\nПричина: ${escapeHtml(e.message ?: "неизвестна")}"
    }

    private companion object {
        val log = LoggerFactory.getLogger(PortfolioCommand::class.java)
    }
}
