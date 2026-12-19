package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Recommendation
import ru.enzolu.invest.domain.instrument.InstrumentUid

fun interface RecommendationHistory {
    fun latest(uids: Set<InstrumentUid>, through: LocalDate): List<Recommendation>
}
