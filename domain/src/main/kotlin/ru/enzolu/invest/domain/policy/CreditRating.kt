package ru.enzolu.invest.domain.policy

import java.util.Locale

/** Normalized agency rating on the common letter scale; higher compares greater. */
class CreditRating private constructor(val grade: String) : Comparable<CreditRating> {

    override fun compareTo(other: CreditRating): Int = SCALE.indexOf(other.grade).compareTo(SCALE.indexOf(grade))
    override fun equals(other: Any?): Boolean = other is CreditRating && grade == other.grade
    override fun hashCode(): Int = grade.hashCode()
    override fun toString(): String = grade

    companion object {
        /** Scale best to worst. */
        val SCALE: List<String> = listOf(
            "AAA", "AA+", "AA", "AA-", "A+", "A", "A-", "BBB+", "BBB", "BBB-",
            "BB+", "BB", "BB-", "B+", "B", "B-", "CCC+", "CCC", "CCC-", "CC", "C", "RD", "SD", "D",
        )

        /** Accepts A-, ruA-, A-(RU), A-.ru and A-|ru|, case-insensitive, with surrounding spaces. */
        fun parse(text: String): CreditRating? {
            val input = text.trim().uppercase(Locale.ROOT)
            val hasPrefix = input.startsWith("RU")
            val suffix = listOf("(RU)", ".RU", "|RU|").firstOrNull(input::endsWith)
            if (hasPrefix && suffix != null) return null
            val normalized = when {
                hasPrefix -> input.removePrefix("RU")
                suffix != null -> input.removeSuffix(suffix)
                else -> input
            }
            val grade = SCALE.firstOrNull { it == normalized } ?: return null
            return CreditRating(grade)
        }
    }
}
