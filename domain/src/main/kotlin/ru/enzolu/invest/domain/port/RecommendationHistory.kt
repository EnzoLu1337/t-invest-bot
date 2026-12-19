package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.instrument.InstrumentUid

fun interface RecommendationHistory {
    /** Includes sold-out instruments and expired trades awaiting a final operation check. */
    fun unsettled(through: LocalDate): List<Recommendation> = emptyList()
    fun executedBuys(uids: Set<InstrumentUid>, through: LocalDate): List<ru.enzolu.invest.domain.digest.ExecutedBuy> = emptyList()
    fun issued(from: LocalDate, through: LocalDate): List<Pair<LocalDate, ru.enzolu.invest.domain.digest.RecommendationDraft>> =
        emptyList()
    fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation>
}
