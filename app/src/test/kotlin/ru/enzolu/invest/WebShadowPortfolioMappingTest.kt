package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.config.toWebSandboxPortfolio
import ru.enzolu.invest.config.toWebShadowOrder
import ru.enzolu.invest.config.webPortfolioState
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import org.junit.jupiter.api.Test

class WebShadowPortfolioMappingTest {
    @Test
    fun `sandbox portfolio uses stored ticker and instrument name`() {
        val uid = InstrumentUid("sandbox-uid")
        val snapshot = PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-12-20"),
            takenAt = Instant.parse("2026-12-20T12:00:00Z"),
            totalValue = Money.of("1000", CurrencyCode.RUB),
            cash = Money.of("500", CurrencyCode.RUB),
            positions = listOf(Position(uid, BigDecimal("2"), Money.of("500", CurrencyCode.RUB), null, null, null, null)),
        )
        val instrument = Instrument(
            uid = uid, figi = "figi", ticker = "SBER", classCode = "TQBR", isin = null,
            type = InstrumentType.SHARE, name = "Сбербанк", sector = null, lot = 1,
            currency = CurrencyCode.RUB, nominal = null, flags = emptySet(), emitterId = null,
            updatedAt = Instant.parse("2026-12-20T11:00:00Z"),
        )

        val position = snapshot.toWebSandboxPortfolio(mapOf(uid to instrument)).positions.single()

        position.ticker shouldBe "SBER"
        position.name shouldBe "Сбербанк"
    }

    @Test
    fun `sandbox order history links recommendation and omits broker identifiers`() {
        val uid = InstrumentUid("sandbox-uid")
        val order = ShadowOrder(
            idempotencyKey = "shadow:secret-key",
            recommendationRunId = 42,
            issuedDate = LocalDate.parse("2026-12-20"),
            accountId = 7,
            instrumentUid = uid,
            side = TradeSide.BUY,
            requestedLots = 2,
            quantityUnits = BigDecimal("2"),
            limitPrice = BigDecimal("100"),
            referencePrice = BigDecimal("99"),
            createdAt = Instant.parse("2026-12-20T12:00:00Z"),
            status = ShadowOrderStatus.FILLED,
            brokerOrderId = "broker-secret",
            executedLots = 2,
            executedPrice = BigDecimal("100"),
            receivedAt = Instant.parse("2026-12-20T12:01:00Z"),
        )

        val web = order.toWebShadowOrder(emptyMap())

        web.recommendationRunId shouldBe 42
        web.instrument shouldBe "Инструмент без названия"
        web.status shouldBe "FILLED"
        web.fillRatio shouldBe "1.000000000000"
    }

    @Test
    fun `sandbox portfolio state distinguishes fresh stale and unavailable data`() {
        val fresh = PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-12-21"),
            takenAt = Instant.parse("2026-12-21T11:00:00Z"),
            totalValue = Money.of("1", CurrencyCode.RUB),
            cash = Money.of("1", CurrencyCode.RUB),
            positions = emptyList(),
        )
        val now = Instant.parse("2026-12-21T12:00:00Z")

        webPortfolioState(true, 1, Result.success(fresh), fresh, now) shouldBe "FRESH"
        webPortfolioState(true, 1, Result.success(fresh.copy(takenAt = now.minusSeconds(86_401))),
            fresh.copy(takenAt = now.minusSeconds(86_401)), now) shouldBe "STALE"
        webPortfolioState(true, 1, Result.failure(IllegalStateException()), null, now) shouldBe "UNAVAILABLE"
        webPortfolioState(true, 0, null, null, now) shouldBe "NO_ACCOUNT"
    }
}
