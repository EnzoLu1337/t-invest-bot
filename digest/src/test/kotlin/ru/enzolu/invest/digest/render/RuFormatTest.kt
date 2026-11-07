package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

class RuFormatTest {

    /** `_` stands for the no-break space used as grouping separator. */
    private fun nb(text: String) = text.replace('_', ' ')

    @Test
    fun `money has two decimals, grouping and a currency sign`() {
        RuFormat.money(Money.of("1234567.891", CurrencyCode.RUB)) shouldBe nb("1_234_567,89 ₽")
        RuFormat.money(Money.of("-0.5", CurrencyCode.USD)) shouldBe "-0,50 $"
        RuFormat.money(Money.of("10", CurrencyCode.CNY)) shouldBe "10,00 CNY"
    }

    @Test
    fun `quantity drops trailing zeros`() {
        RuFormat.quantity(BigDecimal("1500.5")) shouldBe nb("1_500,5")
        RuFormat.quantity(BigDecimal("100")) shouldBe "100"
    }

    @Test
    fun `percent has one decimal`() {
        RuFormat.percent(Ratio.ofPercent("12.345")) shouldBe "12,3 %"
    }

    @Test
    fun `numbers, changes, percentage points, rates and dates`() {
        RuFormat.number(BigDecimal("2509.26"), 2) shouldBe nb("2_509,26")
        RuFormat.number(BigDecimal("80.6761"), 4) shouldBe "80,6761"
        RuFormat.change(Ratio.ofPercent("0.52")) shouldBe "+0,5 %"
        RuFormat.change(Ratio.ofPercent("-1.26")) shouldBe "-1,3 %"
        RuFormat.change(Ratio.ZERO) shouldBe "0,0 %"
        RuFormat.pp(Pp(BigDecimal("-0.0398"))) shouldBe "-0,04 п.п."
        RuFormat.pp(Pp(BigDecimal("1.5"))) shouldBe "+1,50 п.п."
        RuFormat.percentValue(BigDecimal("14.0602")) shouldBe "14,06 %"
        RuFormat.rate(BigDecimal("14")) shouldBe "14 %"
        RuFormat.rate(BigDecimal("16.5")) shouldBe "16,5 %"
        RuFormat.date(LocalDate.parse("2026-10-30")) shouldBe "30.10.2026"
    }

    @Test
    fun `a change that rounds to zero has no sign`() {
        RuFormat.change(Ratio.ofPercent("0.04")) shouldBe "0,0 %"
        RuFormat.change(Ratio.ofPercent("-0.04")) shouldBe "0,0 %"
        RuFormat.pp(Pp(BigDecimal("0.004"))) shouldBe "0,00 п.п."
        RuFormat.pp(Pp(BigDecimal("-0.004"))) shouldBe "0,00 п.п."
    }

    @Test
    fun `signed money that rounds to zero has no sign`() {
        RuFormat.signedMoney(Money.of("0.004", CurrencyCode.RUB)) shouldBe "0,00 ₽"
        RuFormat.signedMoney(Money.of("-0.004", CurrencyCode.RUB)) shouldBe "0,00 ₽"
        RuFormat.signedMoney(Money.of("12345.678", CurrencyCode.USD)) shouldBe nb("+12_345,68 $")
    }

    @Test
    fun `html special characters are escaped`() {
        escapeHtml("<a & b>") shouldBe "&lt;a &amp; b&gt;"
    }
}
