package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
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
    fun `html special characters are escaped`() {
        escapeHtml("<a & b>") shouldBe "&lt;a &amp; b&gt;"
    }
}
