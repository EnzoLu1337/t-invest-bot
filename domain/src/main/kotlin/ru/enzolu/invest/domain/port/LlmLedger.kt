package ru.enzolu.invest.domain.port

import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

enum class LlmTask { DIGEST, IDEAS, SEARCH, EXTRACTION, ASSISTANT, DEEP, REVIEW }

/** Transport result only. A successful response may still fail business validation. */
data class LlmUsage(
    val successful: Boolean,
    val costUsd: BigDecimal? = null,
    val input: Int? = null,
    val output: Int? = null,
    val cached: Int? = null,
    val estimated: Boolean = false,
)

data class LlmCall(val task: LlmTask, val model: String?, val usage: LlmUsage?)

data class ProviderBudget(
    val usedUsd: BigDecimal? = null,
    val limitUsd: BigDecimal? = null,
    val warningThreshold: BigDecimal? = null,
    val rejection: String? = null,
)

fun interface ProviderBudgetSource {
    fun read(): ProviderBudget?
}

/** Each reservation is durable before dispatch. Missing results still consume a slot. */
interface LlmLedger {
    fun reserve(at: Instant, task: LlmTask, model: String?, limit: Int): Long?
    fun finish(id: Long, result: LlmUsage)
    fun calls(day: LocalDate): List<LlmCall>
}
