package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.money.CurrencyCode

class FactTextTest {
    private val date = LocalDate.of(2026, 12, 1)

    @Test
    fun `candidate yield curve duration uses days and common market tenors use years`() {
        val market = Fact("F1", FactMetric.CURVE_YIELD, FactValue.Decimal("10".toBigDecimal(), FactUnit.PERCENT),
            FactSource.MOEX_ISS, date, dimension = "2")
        observationFactLabel(market) shouldBe "Кривая ОФЗ 2 г."
        observationFactLabel(market.copy(instrumentRef = "CAND_1", dimension = "730")) shouldBe "Кривая ОФЗ 730 дн."
    }

    @Test
    fun `candidate closing prices are quoted per security while FX retains the quoted currency`() {
        val quote = Fact("F2", FactMetric.CLOSE_TO,
            FactValue.Decimal("1020".toBigDecimal(), FactUnit.RUB_PER_UNIT, CurrencyCode.RUB),
            FactSource.MOEX_ISS, date, instrumentRef = "CAND_1")
        val fx = Fact("F3", FactMetric.FX,
            FactValue.Decimal("90".toBigDecimal(), FactUnit.RUB_PER_UNIT, CurrencyCode.USD),
            FactSource.CBR, date, dimension = "USD")
        formatValue(fx) shouldContain "₽ за USD"
        formatValue(quote) shouldContain "₽ за бумагу"
    }
}
