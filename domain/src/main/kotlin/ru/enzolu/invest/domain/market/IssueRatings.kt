package ru.enzolu.invest.domain.market

import java.time.Instant
import java.time.LocalDate

/** Public CBR observation, not an agency-confirmed policy rating. */
data class IssueRating(
    val agency: String,
    val grade: String?,
    val published: LocalDate,
    val objectType: String,
    val action: String,
) {
    val withdrawn: Boolean get() = "WD" in action.split(',')
    val structuredFinance: Boolean get() = grade?.endsWith("(ru.sf)", ignoreCase = true) == true
}

/** Null means lookup failed; an empty list means a complete search returned no rows. */
data class RatingCheck(val isin: String, val checkedAt: Instant, val rows: List<IssueRating>?)

private val isinFormat = Regex("[A-Z]{2}[A-Z0-9]{9}[0-9]")

fun validIsin(value: String?): Boolean {
    if (value == null || !isinFormat.matches(value)) return false
    // ISO 6166: expand letters to 10..35 before checking the Luhn digit.
    val digits = value.map { it.digitToInt(36) }.joinToString("")
    return digits.reversed().mapIndexed { index, c ->
        val n = c.digitToInt() * (1 + index % 2)
        n / 10 + n % 10
    }.sum() % 10 == 0
}
