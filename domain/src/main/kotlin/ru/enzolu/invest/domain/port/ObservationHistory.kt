package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.WatchEntry

/** Evidence from one fully delivered official issue. */
data class DigestObservation(
    val date: LocalDate,
    val code: String,
    val entry: WatchEntry,
    val facts: List<Fact>,
    val previousDate: LocalDate?,
    val recommendation: ru.enzolu.invest.domain.digest.RecommendationDraft? = null,
)

fun interface ObservationHistory {
    /** Null date means the latest sent official issue, even if it had no observations. */
    fun find(number: Int, date: LocalDate?): DigestObservation?
}
