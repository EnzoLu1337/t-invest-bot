package ru.enzolu.invest.storage

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.KeyRateRepository

@SpringBootTest(classes = [StorageTestApplication::class])
@Import(PostgresTestcontainer::class)
@Transactional
class MacroRepositoriesTest @Autowired constructor(
    private val keyRates: KeyRateRepository,
    private val fxRates: FxRateRepository,
    private val gCurve: GCurveRepository,
) {

    private fun date(text: String) = LocalDate.parse(text)

    @Test
    fun `key rates are upserted by date and read oldest first`() {
        keyRates.saveAll(listOf(KeyRate(date("2026-10-30"), BigDecimal("14")), KeyRate(date("2026-10-23"), BigDecimal("16.5"))))
        keyRates.saveAll(listOf(KeyRate(date("2026-10-30"), BigDecimal("14.5"))))

        keyRates.findRange(date("2026-10-01"), date("2026-10-31")) shouldContainExactly listOf(
            KeyRate(date("2026-10-23"), BigDecimal("16.5")),
            KeyRate(date("2026-10-30"), BigDecimal("14.5")),
        )
        keyRates.latestDate() shouldBe date("2026-10-30")
    }

    @Test
    fun `official FX rates are keyed by date and currency`() {
        val usd = OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761"))
        val cny = OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844"))
        val usdNext = OfficialFx(date("2026-10-31"), CurrencyCode.USD, BigDecimal("80.5573"))
        fxRates.saveAll(listOf(usdNext, usd, cny))

        fxRates.findRange(date("2026-10-30"), date("2026-10-31")) shouldContainExactly listOf(cny, usd, usdNext)
        fxRates.latestDate() shouldBe date("2026-10-31")
    }

    @Test
    fun `G-curve points by date and the newest dates`() {
        val points = listOf(
            GCurvePoint(date("2026-10-30"), BigDecimal("10"), BigDecimal("16.5553")),
            GCurvePoint(date("2026-10-30"), BigDecimal("0.25"), BigDecimal("13.2776")),
            GCurvePoint(date("2026-10-29"), BigDecimal("1"), BigDecimal("14.1")),
        )
        gCurve.saveAll(points)

        gCurve.findOn(date("2026-10-30")) shouldContainExactly listOf(points[1], points[0])
        gCurve.latestDates(2) shouldContainExactly listOf(date("2026-10-30"), date("2026-10-29"))
        gCurve.latestDates(1) shouldContainExactly listOf(date("2026-10-30"))
    }

    @Test
    fun `empty tables have no latest date`() {
        keyRates.latestDate() shouldBe null
        fxRates.latestDate() shouldBe null
        gCurve.latestDates(2) shouldBe emptyList()
    }
}
