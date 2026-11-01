package ru.enzolu.invest.domain.market

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate

class MarketDataTest {
    private val date = LocalDate.parse("2026-10-30")

    @Test
    fun `T-Invest class codes map to MOEX ISS markets`() {
        MoexMarket.ofBoard("TQBR") shouldBe MoexMarket.SHARES
        MoexMarket.ofBoard("TQTF") shouldBe MoexMarket.SHARES
        MoexMarket.ofBoard("TQOB") shouldBe MoexMarket.BONDS
        MoexMarket.ofBoard("TQCB") shouldBe MoexMarket.BONDS
        MoexMarket.ofBoard("TQIR") shouldBe MoexMarket.BONDS
        MoexMarket.ofBoard("SNDX") shouldBe MoexMarket.INDEX
        MoexMarket.ofBoard("RTSI") shouldBe MoexMarket.INDEX
        MoexMarket.ofBoard("SPBRU") shouldBe null
        MoexMarket.BONDS.unit shouldBe QuoteUnit.PERCENT_OF_NOMINAL
        MoexMarket.INDEX.path shouldBe "index"
    }

    @Test
    fun `official rate converts to an FX rate at Moscow midnight`() {
        OfficialFx(date, CurrencyCode.USD, BigDecimal("80.6761")).toFxRate() shouldBe
            FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal("80.6761"), Instant.parse("2026-10-29T21:00:00Z"))
    }

    @Test
    fun `canonical strips trailing zeros and never leaves a negative scale`() {
        BigDecimal("15.8000").canonical() shouldBe BigDecimal("15.8")
        BigDecimal("1E+3").canonical() shouldBe BigDecimal("1000")
    }

    @Test
    fun `market values must be canonical and closes positive`() {
        shouldThrow<IllegalArgumentException> {
            DailyBar("SBER", "TQBR", date, BigDecimal("296.40"), QuoteUnit.CURRENCY, null)
        }
        shouldThrow<IllegalArgumentException> {
            DailyBar("SBER", "TQBR", date, BigDecimal.ZERO, QuoteUnit.CURRENCY, null)
        }
        shouldThrow<IllegalArgumentException> { KeyRate(date, BigDecimal("14.00")) }
        shouldThrow<IllegalArgumentException> { OfficialFx(date, CurrencyCode.RUB, BigDecimal.ONE) }
    }
}
