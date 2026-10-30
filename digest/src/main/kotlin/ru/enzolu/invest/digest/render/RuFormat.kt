package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio

/** Russian number formatting for bot output: comma decimals, no-break space grouping. Display rounding only. */
internal object RuFormat {

    private const val NO_BREAK_SPACE = ' '

    fun money(money: Money): String = "${decimal(money.amount, 2)} ${currencySign(money.currency)}"

    fun quantity(quantity: BigDecimal): String = format("#,##0.#########", quantity)

    fun percent(ratio: Ratio): String = "${decimal(ratio.toPercent(), 1)} %"

    private fun decimal(value: BigDecimal, scale: Int): String =
        format("#,##0." + "0".repeat(scale), value.setScale(scale, RoundingMode.HALF_EVEN))

    /** DecimalFormat is not thread-safe, so one instance per call. */
    private fun format(pattern: String, value: BigDecimal): String {
        val symbols = DecimalFormatSymbols(Locale.ROOT).apply {
            groupingSeparator = NO_BREAK_SPACE
            decimalSeparator = ','
        }
        return DecimalFormat(pattern, symbols).apply { roundingMode = RoundingMode.HALF_EVEN }.format(value)
    }

    private fun currencySign(currency: CurrencyCode): String = when (currency) {
        CurrencyCode.RUB -> "₽"
        CurrencyCode.USD -> "$"
        CurrencyCode("EUR") -> "€"
        else -> currency.code
    }
}
