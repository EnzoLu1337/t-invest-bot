package ru.enzolu.invest.analytics.evaluation

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import org.junit.jupiter.api.Test

class ShadowPortfolioMetricsTest {
    @Test
    fun `calculates broker unrealized and shadow realized pnl`() {
        val uid = InstrumentUid("share-1")
        val snapshot = PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-12-21"),
            takenAt = Instant.parse("2026-12-21T12:00:00Z"),
            totalValue = Money.of("120", CurrencyCode.RUB),
            cash = Money.of("0", CurrencyCode.RUB),
            positions = listOf(
                Position(uid, BigDecimal("10"), Money.of("120", CurrencyCode.RUB),
                    Money.of("10", CurrencyCode.RUB), Money.of("10", CurrencyCode.RUB), null, null),
            ),
        )
        val buy = order(uid, TradeSide.BUY, "10", "10", "10", "2026-12-20T10:00:00Z")
        val sell = order(uid, TradeSide.SELL, "4", "12", "4", "2026-12-21T10:00:00Z")

        val result = ShadowPortfolioMetrics.calculate(snapshot, listOf(buy, sell))

        result.unrealized?.amount shouldBe BigDecimal("20.000000000")
        result.realized?.amount shouldBe BigDecimal("8.000000000")
        for (unverified in listOf(sell.copy(bond = true), sell.copy(executedCurrency = "pt."),
            sell.copy(executedCurrency = null))) {
            val incomplete = ShadowPortfolioMetrics.calculate(snapshot, listOf(buy, unverified))
            incomplete.realizedComplete shouldBe false
            incomplete.realized shouldBe null
        }
        result.realizedComplete shouldBe true
        result.unrealizedComplete shouldBe true
    }

    @Test
    fun `marks pnl incomplete when broker cost basis is unavailable`() {
        val snapshot = PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-12-21"),
            takenAt = Instant.parse("2026-12-21T12:00:00Z"),
            totalValue = Money.of("120", CurrencyCode.RUB),
            cash = Money.of("0", CurrencyCode.RUB),
            positions = listOf(
                Position(InstrumentUid("share-1"), BigDecimal("10"), Money.of("120", CurrencyCode.RUB),
                    null, null, null, null),
            ),
        )

        val result = ShadowPortfolioMetrics.calculate(snapshot, emptyList())

        result.unrealized shouldBe null
        result.unrealizedComplete shouldBe false
        result.realized shouldBe null
        result.realizedComplete shouldBe false
    }

    @Test
    fun `a sale cannot draw inventory from a prior account and unmatched sales have no known result`() {
        val uid = InstrumentUid("share-1")
        val buy = order(uid, TradeSide.BUY, "1", "10", "1", "2026-12-20T10:00:00Z")
        val sell = order(uid, TradeSide.SELL, "1", "12", "1", "2026-12-21T10:00:00Z").copy(accountId = 8)
        for (orders in listOf(listOf(buy, sell), listOf(sell))) {
            val result = ShadowPortfolioMetrics.calculate(null, orders)
            result.realized shouldBe null
            result.realizedComplete shouldBe false
        }
    }

    @Test
    fun `foreign unpriced fills do not hide a proven break-even sale for the snapshot account`() {
        val uid = InstrumentUid("share-1")
        val buy = order(uid, TradeSide.BUY, "1", "10", "1", "2026-12-20T10:00:00Z")
        val sell = order(uid, TradeSide.SELL, "1", "10", "1", "2026-12-21T10:00:00Z")
        val unknown = buy.copy(accountId = 8, executedCurrency = null)
        val snapshot = PortfolioSnapshot(
            accountId = 7, tradingDate = sell.issuedDate, takenAt = sell.createdAt,
            totalValue = Money.zero(CurrencyCode.RUB), cash = Money.zero(CurrencyCode.RUB), positions = emptyList(),
        )

        val result = ShadowPortfolioMetrics.calculate(snapshot, listOf(unknown, buy, sell))

        result.realized shouldBe Money.zero(CurrencyCode.RUB)
        result.realizedComplete shouldBe true
    }

    private fun order(
        uid: InstrumentUid,
        side: TradeSide,
        lots: String,
        price: String,
        units: String,
        createdAt: String,
    ) = ShadowOrder(
        idempotencyKey = "shadow:${side.name}:${createdAt}",
        recommendationRunId = 1,
        issuedDate = LocalDate.parse("2026-12-21"),
        accountId = 7,
        instrumentUid = uid,
        side = side,
        requestedLots = lots.toLong(),
        quantityUnits = BigDecimal(units),
        limitPrice = BigDecimal(price),
        referencePrice = BigDecimal(price),
        createdAt = Instant.parse(createdAt),
        status = ShadowOrderStatus.FILLED,
        brokerOrderId = "broker-${side.name}",
        executedLots = lots.toLong(),
        executedPrice = BigDecimal(price),
        executedCurrency = "rub",
        receivedAt = Instant.parse(createdAt),
    )
}
