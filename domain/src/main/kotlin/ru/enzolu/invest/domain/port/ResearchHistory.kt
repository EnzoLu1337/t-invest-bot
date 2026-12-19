package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid

fun interface ResearchHistory {
    /** Last complete headline scan shown in a delivered official digest, through the given Moscow day. */
    fun latest(uids: Set<InstrumentUid>, through: LocalDate): Map<InstrumentUid, LocalDate>
}
