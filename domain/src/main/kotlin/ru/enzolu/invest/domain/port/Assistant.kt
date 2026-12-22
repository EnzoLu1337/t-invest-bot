package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate

enum class Topic { PORTFOLIO, POSITION, QUOTE, BOND, MARKET, EVENTS, DIGEST, RECOMMENDATIONS, THESIS, WATCHLIST, RESEARCH, CANDIDATES }
enum class Signal { DATED, INCOMPLETE, MISSING, AMBIGUOUS, YIELD_GAP, FIXED, FLOATING, EXPIRED, CONFLICT }
enum class Focus { INTERPRET, RISK, COMPARE, YIELD, RATE }

data class Dialogue(val topics: Set<Topic>, val instrument: String?, val signals: Set<Signal>)
interface DialogueMemory {
    fun recent(): List<Dialogue>
    fun append(turn: Dialogue)
}

data class IssueExcerpt(val day: LocalDate, val html: String, val more: Boolean)
fun interface LastIssue {
    fun firstPart(): IssueExcerpt?
    fun lastPublishedAt(): Instant? = null
}

/** No free text, identifiers, private values or tool arguments cross this port. */
data class Explanation(val topics: Set<Topic>, val signals: Set<Signal>, val deep: Boolean, val focus: Focus = Focus.INTERPRET)
sealed interface ExplanationResult {
    data class Text(val value: String) : ExplanationResult
    enum class Failure : ExplanationResult { LIMIT, REFUSED, UNAVAILABLE }
}
fun interface Explainer {
    fun explain(request: Explanation): ExplanationResult
}

enum class ToolRouteStatus { SELECTED, UNCERTAIN, UNAVAILABLE }

/** Chooses only from the read-only Assistant topics. Query arguments stay local to the Assistant. */
data class ToolRoute(val status: ToolRouteStatus, val topics: Set<Topic> = emptySet())

fun interface ToolRouter {
    fun route(question: String, localTopics: Set<Topic>): ToolRoute
}
