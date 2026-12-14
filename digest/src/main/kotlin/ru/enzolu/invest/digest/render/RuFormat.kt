package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

/** Russian number formatting for bot output: comma decimals, no-break space grouping. Display rounding only. */
internal object RuFormat {

    private const val NO_BREAK_SPACE = ' '

    /** DateTimeFormatter is thread-safe, unlike DecimalFormat, so one shared instance. */
    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy")

    fun money(money: Money): String = "${decimal(money.amount, 2)} ${currencySign(money.currency)}"

    /** Money with an explicit plus: "+164,00 ₽", "-32,85 ₽"; an amount that rounds to zero is "0,00 ₽". */
    fun signedMoney(money: Money): String = "${signed(money.amount, 2)} ${currencySign(money.currency)}"

    fun quantity(quantity: BigDecimal): String = format("#,##0.#########", quantity)

    fun percent(ratio: Ratio): String = "${decimal(ratio.toPercent(), 1)} %"

    fun number(value: BigDecimal, scale: Int): String = decimal(value, scale)

    /** Signed change with one decimal: "+0,5 %", "-1,3 %"; a change that rounds to zero is "0,0 %". */
    fun change(ratio: Ratio): String = "${signed(ratio.toPercent(), 1)} %"

    fun performance(ratio: Ratio): String = "${signed(ratio.toPercent(), 2)} %"

    /** Signed difference of percentages with two decimals: "+1,50 п.п.", "-0,04 п.п.". */
    fun pp(pp: Pp): String = "${signed(pp.value, 2)} п.п."

    /** A value already in percent (yields): two decimals. */
    fun percentValue(percent: BigDecimal): String = "${decimal(percent, 2)} %"

    /** A rate in percent without trailing zeros: "14 %", "16,5 %". */
    fun rate(percent: BigDecimal): String = "${format("#,##0.##", percent)} %"

    fun date(date: LocalDate): String = DATE.format(date)

    /** The sign follows the rounded value, so a value that rounds to zero gets none (BigDecimal has no negative zero). */
    private fun signed(value: BigDecimal, scale: Int): String {
        val rounded = value.setScale(scale, RoundingMode.HALF_EVEN)
        return (if (rounded.signum() > 0) "+" else "") + decimal(rounded, scale)
    }

    private fun decimal(value: BigDecimal, scale: Int): String {
        val pattern = if (scale == 0) "#,##0" else "#,##0." + "0".repeat(scale)
        return format(pattern, value.setScale(scale, RoundingMode.HALF_EVEN))
    }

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
