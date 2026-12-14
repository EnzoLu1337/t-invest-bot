package ru.enzolu.invest.domain.market

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Collections
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money

/** Schedule and estimate eligibility; booked income does not depend on it. */
fun Instrument.supportsShareCalendar(): Boolean = type == InstrumentType.SHARE && classCode == "TQBR" &&
    currency == CurrencyCode.RUB && (shareType == ShareType.COMMON || shareType == ShareType.PREFERRED)

enum class CorporateKind { DIVIDEND, REPORT }

data class CorporateKey(val uid: InstrumentUid, val kind: CorporateKind)

data class EventWindow(val from: LocalDate, val through: LocalDate) {
    init {
        require(from <= through)
    }

    operator fun contains(date: LocalDate): Boolean = date in from..through

    companion object {
        fun of(day: LocalDate, kind: CorporateKind, pending: LocalDate? = null): EventWindow {
            val start = if (kind == CorporateKind.REPORT) day.minusDays(14)
            else minOf(day.minusDays(90), pending ?: day).coerceAtLeast(day.minusDays(365))
            return EventWindow(start, day.plusDays(90))
        }
    }
}

sealed interface CorporateRow {
    val at: Instant
    val createdAt: Instant?
    val day: LocalDate get() = at.atZone(ZoneOffset.UTC).toLocalDate()
}

data class DividendRow(
    override val at: Instant,
    val amount: Money?,
    val lastBuy: Instant? = null,
    val payment: Instant? = null,
    val declared: Instant? = null,
    val type: String = "",
    val close: Money? = null,
    override val createdAt: Instant? = null,
) : CorporateRow

data class ReportRow(
    override val at: Instant,
    val year: Int,
    val number: Int,
    val period: String,
    override val createdAt: Instant? = null,
) : CorporateRow

enum class CorporateFailure { INVALID, UNAVAILABLE, AUTH, QUOTA }

class CorporateCheck(
    val key: CorporateKey,
    val window: EventWindow,
    val attemptedAt: Instant,
    val completedAt: Instant,
    rows: List<CorporateRow>?,
    val failure: CorporateFailure? = null,
    val id: Long = 0,
) {
    val rows: List<CorporateRow>? = rows?.let { Collections.unmodifiableList(ArrayList(it)) }

    init {
        require((this.rows == null) == (failure != null) && completedAt >= attemptedAt)
        require(this.rows.orEmpty().all {
            (it is DividendRow) == (key.kind == CorporateKind.DIVIDEND) && it.day in window
        })
    }

    fun copy(
        key: CorporateKey = this.key,
        window: EventWindow = this.window,
        attemptedAt: Instant = this.attemptedAt,
        completedAt: Instant = this.completedAt,
        rows: List<CorporateRow>? = this.rows,
        failure: CorporateFailure? = this.failure,
        id: Long = this.id,
    ): CorporateCheck = CorporateCheck(
        key = key,
        window = window,
        attemptedAt = attemptedAt,
        completedAt = completedAt,
        rows = rows,
        failure = failure,
        id = id,
    )
}
