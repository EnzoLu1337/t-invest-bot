package ru.enzolu.invest.telegram

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.consistency.ConsistencyReport
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.Returns
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.render.PortfolioRenderer
import ru.enzolu.invest.digest.render.PortfolioReport
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot

class PortfolioCommandTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val sync = AccountSync(
        account = Account(1, "2000123456", AccountKind.REAL, "Брокерский счёт", true),
        snapshot = PortfolioSnapshot(
            accountId = 1, tradingDate = LocalDate.parse("2026-10-30"), takenAt = Instant.parse("2026-10-30T16:05:00Z"),
            totalValue = rub("500"), cash = rub("500"), positions = emptyList(),
        ),
        consistency = ConsistencyReport(emptyList(), totalChecked = true),
        instruments = emptyMap(),
        savedOperations = 0,
    )
    private val plain = PortfolioRenderer()

    private val zero = rub("0")
    private val noFlows = CashFlowSummary(zero, zero, zero, zero, zero, zero, zero, zero, 0)

    /** Metrics of an account without operations, history or market data. */
    private fun bareAnalysis(sync: AccountSync) = AccountAnalysis(
        sync = sync, positions = emptyList(), allocation = null, fxDate = null,
        incomeTotal = noFlows, incomeYear = noFlows, realized = RealizedReport(zero, emptyList(), emptyList()),
        returns = Returns(null, null, null), events = emptyList(),
        rateSensitivity = RateSensitivity(zero, emptyMap(), emptyList()), cashCost = null,
    )

    @Test
    fun `live portfolio is rendered with its metrics`() {
        val command = PortfolioCommand(
            live = { listOf(sync) },
            stored = { error("stored must not be read when live works") },
            analyze = { bareAnalysis(it) },
            report = PortfolioReport(plain),
            plain = plain,
        )

        command.run() shouldBe PortfolioReport(plain).compact(listOf(bareAnalysis(sync)), stale = false)
    }

    @Test
    fun `details render all metrics from stored data without broker access`() {
        val command = PortfolioCommand({ error("unexpected sync") }, { listOf(sync) }, ::bareAnalysis, PortfolioReport(plain), plain)
        command.details() shouldBe "Сохранённые снимки\n" + PortfolioReport(plain).render(listOf(bareAnalysis(sync)), stale = false)
    }

    @Test
    fun `a failing analysis falls back to the plain portfolio`() {
        val command = PortfolioCommand(
            live = { listOf(sync) },
            stored = { error("stored must not be read when live works") },
            analyze = { throw ArithmeticException("Division by zero") },
            report = PortfolioReport(plain),
            plain = plain,
        )

        command.run() shouldBe """
            <b>Портфель</b>

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 500,00 ₽ · деньги: 500,00 ₽

            Метрики недоступны: внутренняя ошибка, подробности в логах.
        """.trimIndent()
    }

    @Test
    fun `stale fallback with a failing analysis keeps both notes`() {
        val command = PortfolioCommand(
            live = { throw IllegalStateException("broken mapping") },
            stored = { listOf(sync) },
            analyze = { throw ArithmeticException("Division by zero") },
            report = PortfolioReport(plain),
            plain = plain,
        )

        command.run() shouldBe """
            <b>Портфель</b>
            T-Invest недоступен — показан последний сохранённый снимок.

            <b>Брокерский счёт</b> · 30.10.2026 19:05 МСК
            Всего: 500,00 ₽ · деньги: 500,00 ₽

            Метрики недоступны: внутренняя ошибка, подробности в логах.

            Причина: внутренняя ошибка, подробности в логах.
        """.trimIndent()
    }

    @Test
    fun `a failing stored read propagates to the poller`() {
        val command = PortfolioCommand(
            live = { throw BrokerException("T-Invest GetAccounts UNAVAILABLE") },
            stored = { throw IllegalStateException("database is down") },
            analyze = { bareAnalysis(it) },
            report = PortfolioReport(plain),
            plain = plain,
        )

        shouldThrow<IllegalStateException> { command.run() }.message shouldBe "database is down"
    }
}
