package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.RecommendationDraft
import ru.enzolu.invest.domain.digest.ReviewKind
import ru.enzolu.invest.domain.digest.WatchEntry

import ru.enzolu.invest.domain.instrument.InstrumentUid

data class RecommendationKey(val runId: Long, val uid: InstrumentUid)

data class ComparisonFact(val instrumentCode: String, val fact: Fact)

/** Local evidence from one published issue. Comparisons never support a trade. */
data class DigestObservation(
    val date: LocalDate,
    val code: String,
    val entry: WatchEntry,
    val facts: List<Fact>,
    val previousDate: LocalDate?,
    val recommendation: ru.enzolu.invest.domain.digest.RecommendationDraft? = null,
    val previousRecommendation: RecommendationDraft? = null,
    val reviewKind: ReviewKind? = null,
    val reviewReason: EvidenceStatement? = null,
    val contextFacts: List<Fact> = emptyList(),
    val comparisonFacts: List<ComparisonFact> = emptyList(),
)

fun interface ObservationHistory {
    /** Ordinals and fact IDs cannot identify an issue across runs. */
    fun forRecommendation(key: RecommendationKey): DigestObservation? = null

    /** Null date means the latest sent official issue, even if it had no observations. */
    fun find(number: Int, date: LocalDate?): DigestObservation?
}
