package ru.enzolu.invest.domain.digest

import java.time.LocalDate
import ru.enzolu.invest.domain.instrument.InstrumentUid

enum class Stance { POSITIVE, NEUTRAL, NEGATIVE }
enum class Advice { WATCH, HOLD, AVOID, CANCEL }

data class InvestmentThesis(
    val stance: Stance,
    val businessView: String,
    val valuationView: String?,
    val horizonDays: Int,
) {
    init {
        require(businessView.isNotBlank() && valuationView?.isBlank() != true)
        require(horizonDays > 0)
    }

    fun reviewBy(confirmed: LocalDate): LocalDate = confirmed.plusDays((horizonDays / 4).coerceIn(1, 90).toLong())
}

/** Non-trading decisions reference the immutable facts of their own issue. */
data class RecommendationDraft(
    val uid: InstrumentUid,
    val code: String,
    val action: Advice,
    val thesis: InvestmentThesis,
    val validUntil: LocalDate,
    val evidence: List<String>,
    val reason: String,
    val counterArgument: String,
    val uncertainty: String,
    val blocks: Set<String> = emptySet(),
) {
    init {
        require(listOf(code, reason, counterArgument, uncertainty).none(String::isBlank))
        require(blocks.none(String::isBlank))
        require(evidence.isNotEmpty() && evidence.none(String::isBlank))
    }
}

data class Recommendation(
    val draft: RecommendationDraft,
    val createdRunId: Long,
    val lastReviewedRunId: Long,
    val previousRunId: Long?,
    val version: Int,
    val reviewBy: LocalDate,
)
