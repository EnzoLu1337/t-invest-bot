package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid

enum class CandidateKind { SHARE, BOND, FUND }

enum class CandidateTransition { NEW, UNCHANGED, CHANGED }

data class CandidateLifecycleEntry(
    val week: LocalDate,
    val uid: InstrumentUid,
    val kind: CandidateKind,
    val score: Int,
    val status: CandidateTransition,
    val reason: String,
    val observedAt: Instant,
)

interface CandidateLifecycle {
    fun save(entry: CandidateLifecycleEntry): Boolean
    fun find(week: LocalDate): List<CandidateLifecycleEntry>
}
