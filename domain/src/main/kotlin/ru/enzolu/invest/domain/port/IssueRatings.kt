package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck

enum class RatingStage(val failed: Boolean = true) {
    CONNECTION, BUSY, BROWSER_START, NAVIGATION, CHALLENGE, TIMEOUT, SEARCH_FAILED, REGISTRY_ERROR,
    INVALID_ENVELOPE, PARSER_REJECTED, AGENCY_UNAVAILABLE, AGENCY_MISMATCH,
    AGENCY_BUDGET(false), NO_RATING(false), INFORMATIONAL(false), CONFIRMED(false),
}

class RatingLookupException(val stage: RatingStage) : MarketDataException("Rating lookup failed") {
    init { require(stage.failed) }
}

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
    /** A complete registry search may yield no matches or lack agency confirmation. */
    fun lastSuccessfulAt(isins: Set<String>, asOf: Instant): Map<String, Instant>
}
