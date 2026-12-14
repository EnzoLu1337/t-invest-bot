package ru.enzolu.invest.analytics.portfolio

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.domain.time.moscowDate

/** Same-UID events only. Both dates are trading dates, not depository timestamps. */
class SplitHistory internal constructor(private val events: List<InstrumentAction>) {
    fun crosses(start: Instant, end: Instant): Boolean = events.any { it.effectiveAt > start && it.effectiveAt <= end }

    fun between(start: LocalDate, end: LocalDate): SplitFactor? {
        var factor: SplitFactor? = null
        for (event in events) {
            val day = event.effectiveAt.moscowDate()
            if (day > end) break
            if (day <= start) continue
            factor = SplitFactor(
                (factor?.oldUnits ?: BigDecimal.ONE) * event.oldUnits.toBigDecimal(),
                (factor?.newUnits ?: BigDecimal.ONE) * event.newUnits.toBigDecimal(),
            )
        }
        return factor
    }

    companion object {
        val NONE = SplitHistory(emptyList())
    }
}

data class SplitFactor(val oldUnits: BigDecimal, val newUnits: BigDecimal) {
    fun adjusted(close: BigDecimal): BigDecimal = (close * oldUnits).divide(newUnits, BigMath.MC)
}
