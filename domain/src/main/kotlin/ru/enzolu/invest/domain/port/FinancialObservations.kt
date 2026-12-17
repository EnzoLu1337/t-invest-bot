package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.time.moscowDate

enum class Issuer(val currency: CurrencyCode, val isin: String) {
    MGNT(CurrencyCode.RUB, "RU000A0JKQU8"),
    PHOR(CurrencyCode.RUB, DividendIssuer.PHOR.isin),
    YDEX(CurrencyCode.RUB, "RU000A107T19"),
    PLZL(CurrencyCode.USD, "RU000A0JNAA8"),
    GMKN(CurrencyCode.USD, "RU0007288411"),
    HYDR(CurrencyCode.RUB, "RU000A0JPKH7")
}

enum class Indicator {
    REVENUE, PROFIT, EBITDA, ADJUSTED_EBITDA, NET_DEBT, LEVERAGE,
    EBITDA_MARGIN, NET_MARGIN, GOLD_THOUSAND_OZ, TCC_PER_OZ
}

/** Native currency amounts, fractional margins, multiples, or production in thousand ounces.
 * Prior is the same reporting period one year earlier, as published alongside the current figure. */
data class FinancialReading(val value: BigDecimal, val prior: BigDecimal?)

data class FinancialObservation(
    val issuer: Issuer,
    val checkedAt: Instant,
    val period: LocalDate,
    val figures: Map<Indicator, FinancialReading>,
) {
    init {
        require(figures.isNotEmpty() && period < checkedAt.moscowDate())
        require(period.dayOfMonth == period.lengthOfMonth())
        require(if (issuer == Issuer.YDEX) period.monthValue % 3 == 0 else period.monthValue == 12)
    }
    val week: LocalDate get() = weekOf(checkedAt)

    companion object {
        fun weekOf(at: Instant): LocalDate = at.moscowDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    }
}

interface FinancialObservations {
    fun append(observation: FinancialObservation): Boolean
    /** Two newest successful observations per issuer at the inclusive cutoff. */
    fun recent(at: Instant): Map<Issuer, List<FinancialObservation>>
}
