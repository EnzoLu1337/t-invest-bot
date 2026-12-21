package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.config.toWebSandboxPortfolio
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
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
}
