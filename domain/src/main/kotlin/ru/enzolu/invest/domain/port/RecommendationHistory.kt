package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.CloseReason
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.instrument.InstrumentUid

data class IssuedRecommendation(
    val date: LocalDate,
    val runId: Long,
    val draft: RecommendationDraft,
    val triggered: Boolean = false,
    val closeReason: CloseReason? = null,
    val cancelled: Boolean = false,
    val version: Int = 1,
    val previousRunId: Long? = null,
    val official: Boolean = false,
    /** Confirmation and publication belong to the same SENT/OFFICIAL trigger for this issue and UID. */
    val officialTriggeredAt: Instant? = null,
    val officialTriggerPublishedAt: Instant? = null,
) {
    val closed: Boolean get() = closeReason != null
}

fun interface RecommendationHistory {
    /** Only OFFICIAL/SENT issues and OFFICIAL/SENT lifecycle events may authorize sandbox work. */
    fun officialUnsettled(through: LocalDate): List<Recommendation> = emptyList()
    fun officialLatest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation> = emptyList()
    fun officialExecutedBuys(uids: Set<InstrumentUid>, through: LocalDate): List<ru.enzolu.invest.domain.digest.ExecutedBuy> =
        emptyList()

    /** Includes sold-out instruments and expired trades awaiting a final operation check. */
    fun unsettled(through: LocalDate): List<Recommendation> = emptyList()
    fun executedBuys(uids: Set<InstrumentUid>, through: LocalDate): List<ru.enzolu.invest.domain.digest.ExecutedBuy> = emptyList()
    fun issued(from: LocalDate, through: LocalDate): List<Pair<LocalDate, ru.enzolu.invest.domain.digest.RecommendationDraft>> =
        emptyList()
    /** Includes the official run id so reports can link persisted sandbox execution rows. */
    fun issuedDetailed(from: LocalDate, through: LocalDate): List<IssuedRecommendation> =
        issued(from, through).map { (date, draft) -> IssuedRecommendation(date, 0, draft) }
    fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation>
}
