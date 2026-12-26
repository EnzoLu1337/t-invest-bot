package ru.enzolu.invest.domain.market

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.domain.policy.CreditRating
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.time.moscowDate

/** CBR observation with optional evidence from a separate agency lookup. */
data class IssueRating(
    val agency: String,
    val grade: String?,
    val published: LocalDate,
    val objectType: String,
    val action: String,
    val releaseUrl: String? = null,
    val confirmedAt: Instant? = null,
) {
    val nkrSlug: String? get() = releaseUrl?.let { NKR_RELEASE.matchEntire(it)?.groupValues?.get(1) }
    val supportedAssignment: Boolean get() = agency in setOf("НКР", "ООО \"НКР\"") && objectType == "TBND" &&
        action == "NW" && grade?.endsWith(".ru") == true && CreditRating.parse(grade) != null && nkrSlug != null

    val withdrawn: Boolean get() = "WD" in action.split(',')
    val structuredFinance: Boolean get() = grade?.endsWith("(ru.sf)", ignoreCase = true) == true
}

private val NKR_RELEASE = Regex("""https://ratings\.ru/ratings/press-releases/([A-Za-z0-9-]{1,100})/""")

/** Null means lookup failed; an empty list means a complete search returned no rows. */
data class RatingCheck(
    val isin: String,
    val checkedAt: Instant,
    val rows: List<IssueRating>?,
    /** Legacy observations did not retain the lookup or agency outcome. */
    val stage: RatingStage? = null,
) {
    /** Never fall back past a later withdrawal, ambiguous publication or unsupported scale. */
    fun latestAssignment(): IssueRating? {
        val date = rows?.maxOfOrNull { it.published } ?: return null
        return rows.singleOrNull { it.published == date }?.takeIf { it.supportedAssignment }
    }

    fun confirmedAssignment(now: Instant): IssueRating? {
        val row = latestAssignment() ?: return null
        val proof = row.confirmedAt ?: return null
        if (checkedAt > now || checkedAt.moscowDate() < now.moscowDate().minusDays(1)) return null
        if (proof > checkedAt || row.published > proof.moscowDate() ||
            proof.moscowDate() <= now.moscowDate().minusDays(90)) return null
        return row
    }
}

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
