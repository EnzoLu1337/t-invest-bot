package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.instrument.InstrumentUid

data class IssuedRecommendation(
    val date: LocalDate,
    val runId: Long,
    val draft: RecommendationDraft,
    val triggered: Boolean = false,
    val closed: Boolean = false,
    val cancelled: Boolean = false,
    val version: Int = 1,
    val previousRunId: Long? = null,
)

fun interface RecommendationHistory {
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
