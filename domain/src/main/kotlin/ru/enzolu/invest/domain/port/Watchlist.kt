package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.instrument.InstrumentUid
import java.time.Instant
import java.time.LocalDate

data class Watched(val uid: InstrumentUid, val ticker: String, val board: String, val isin: String?)

enum class WatchOrigin { SCREEN, USER }
enum class WatchStatus { CANDIDATE, WATCHED, REJECTED, HELD }

/** Screening state. Manual watches remain represented by [Watched]. */
data class WatchCandidate(
    val uid: InstrumentUid,
    val ticker: String,
    val board: String,
    val isin: String?,
    val origin: WatchOrigin = WatchOrigin.SCREEN,
    val bucket: String,
    val need: String,
    val score: Int,
    val scoreBreakdown: String = "{}",
    val status: WatchStatus = WatchStatus.CANDIDATE,
    val reason: String? = null,
    val addedAt: Instant? = null,
    val lastScreenedAt: Instant? = null,
    val lastResearchedAt: Instant? = null,
    val cooldownUntil: LocalDate? = null,
)

interface Watchlist {
    fun entries(): List<Watched>
    fun add(item: Watched): Boolean
    fun remove(uid: InstrumentUid): Boolean

    /** Candidate state is optional for in-memory adapters and legacy callers. */
    fun candidates(): List<WatchCandidate> = emptyList()
    fun saveCandidate(item: WatchCandidate): Boolean = false
    fun updateCandidate(
        uid: InstrumentUid,
        status: WatchStatus,
        reason: String? = null,
        researchedAt: Instant? = null,
        cooldownUntil: LocalDate? = null,
    ): Boolean = false
}
