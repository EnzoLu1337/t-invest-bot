package ru.enzolu.invest.domain.digest

import java.time.Instant
import java.time.LocalDate

/** Local observation or calculation. Never part of a [DecisionRequest]. */
data class CorporateEvidence(
    val accountRef: String,
    val subject: String?,
    val label: String,
    val role: String,
    val date: LocalDate?,
    val checkId: Long?,
    val checkedAt: Instant?,
    val values: Map<String, String> = emptyMap(),
    val formula: String? = null,
    val inputs: List<String> = emptyList(),
)
