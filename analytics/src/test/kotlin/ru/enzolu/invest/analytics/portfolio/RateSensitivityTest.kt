package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.bond.FloaterMetrics
import ru.enzolu.invest.analytics.bond.YieldBasis
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

class RateSensitivityTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val ofz = InstrumentUid("ofz")
    private val floater = InstrumentUid("floater")
    private val unknown = InstrumentUid("unknown")

    @Test
    fun `value change for plus one percentage point`() {
        val fixed = FixedBondMetrics(YieldBasis.MATURITY, LocalDate.parse("2035-07-18"), Ratio.ofPercent("15.8"),
            BigDecimal("6.006429"), BigDecimal("5.184526"))
        val exposures = listOf(
            BondExposure(ofz, rub("10000"), fixed),
            BondExposure(floater, rub("2000"), FloaterMetrics(LocalDate.parse("2026-11-03"), BigDecimal("0.5"))),
            BondExposure(unknown, rub("500"), null),
        )

        val sensitivity = RateSensitivityCalculator.of(exposures, CurrencyCode.RUB)

        sensitivity.byInstrument shouldBe mapOf(ofz to rub("-518.4526"), floater to rub("-10"))
        sensitivity.total shouldBe rub("-528.4526")
        sensitivity.missing shouldBe listOf(unknown)
    }

    @Test
    fun `bonds in another currency are listed as missing`() {
        val eurobond = InstrumentUid("eurobond")
        val metrics = FloaterMetrics(LocalDate.parse("2026-11-03"), BigDecimal("0.5"))
        val exposures = listOf(
            BondExposure(floater, rub("2000"), metrics),
            BondExposure(eurobond, Money.of("1000", CurrencyCode.USD), metrics),
        )

        val sensitivity = RateSensitivityCalculator.of(exposures, CurrencyCode.RUB)

        sensitivity.byInstrument shouldBe mapOf(floater to rub("-10"))
        sensitivity.total shouldBe rub("-10")
        sensitivity.missing shouldBe listOf(eurobond)
    }
}
