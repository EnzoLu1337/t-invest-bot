package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate

enum class MacroKind { CPI, ANNOUNCED, CANCELLED }

/** Day is the CPI period end or auction date. Only normalized public facts cross this boundary. */
data class MacroEvent(
    val kind: MacroKind,
    val sourceId: Long,
    val publishedAt: Instant,
    val day: LocalDate,
    val value: String = "",
) {
    init {
        require(sourceId > 0)
        require(when (kind) {
            MacroKind.CPI -> value.matches(Regex("""\d{1,3},\d{2}"""))
            MacroKind.ANNOUNCED -> value.matches(Regex("""\d{5}(,\d{5})?"""))
            MacroKind.CANCELLED -> value.isEmpty()
        })
    }
}

interface MacroCalendar {
    fun record(events: List<MacroEvent>)
    fun recent(through: Instant): List<MacroEvent>
}
