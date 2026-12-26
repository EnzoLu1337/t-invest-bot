package ru.enzolu.invest.domain.digest

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid

/** Immutable local evidence for one MOEX close. All money amounts are RUB per piece. */
data class BondQuoteBasis(
    val uid: InstrumentUid,
    val code: String,
    val board: String,
    val date: LocalDate,
    val cleanPoints: BigDecimal,
    val nominalRub: BigDecimal,
    val accruedRub: BigDecimal,
    val tickPoints: BigDecimal? = null,
    /** Inclusive, before the next verified principal payment. Absence proves no future nominal. */
    val nominalValidThrough: LocalDate? = null,
) {
    val dirtyRub: BigDecimal get() = cleanPoints.multiply(nominalRub).movePointLeft(2) + accruedRub

    fun matches(uid: InstrumentUid, code: String, date: LocalDate, referenceRub: BigDecimal): Boolean =
        this.uid == uid && this.code == code && this.date == date && code.isNotBlank() &&
            board in setOf("TQOB", "TQCB", "TQIR") && cleanPoints.signum() > 0 &&
            nominalRub.signum() > 0 && accruedRub.signum() >= 0 &&
            (nominalValidThrough == null || nominalValidThrough >= date) &&
            dirtyRub.compareTo(referenceRub) == 0
}
