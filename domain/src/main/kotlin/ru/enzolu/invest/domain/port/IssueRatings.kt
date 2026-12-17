package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck

fun interface IssueRatingSource {
    fun search(isin: String, today: LocalDate): List<IssueRating>
    fun confirm(isin: String, row: IssueRating): Boolean = false
}

/** Newest four observations per issue at or before the snapshot, including failures. */
fun interface IssueRatingHistory {
    fun recent(isins: Set<String>, asOf: Instant): Map<String, List<RatingCheck>>
}

interface IssueRatingRepository {
    fun reserveAgencyQuery(weekStart: LocalDate): Boolean
    fun append(check: RatingCheck)
    fun latest(isins: Set<String>, asOf: Instant): Map<String, RatingCheck>
}
