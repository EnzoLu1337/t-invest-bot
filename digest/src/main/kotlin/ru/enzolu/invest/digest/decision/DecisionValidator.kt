package ru.enzolu.invest.digest.decision

import java.util.Collections
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.DecisionSet
import ru.enzolu.invest.domain.digest.EvidenceStatement
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.WatchEntry
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.ReviewDecision
import ru.enzolu.invest.domain.review.ReviewAction
import ru.enzolu.invest.domain.review.ReviewCoverage
import ru.enzolu.invest.domain.review.ReviewEvidence
import ru.enzolu.invest.domain.review.ValidationFailure

data class ValidationResult(val value: DecisionSet?, val failure: ValidationFailure?) {
    init { require((value == null) != (failure == null)) }
}

/** Independent structural/reference check for optional model commentary. */
object DecisionValidator {
    private val factReference = Regex("\\[F[1-9][0-9]*]")
    private val instrumentCode = Regex("[A-Z0-9_./-]{1,32}")
    private val number = Regex("\\p{N}")

    private val changeMetrics = setOf(FactMetric.VALUE_CHANGE, FactMetric.FLOW_ADJUSTED_CHANGE, FactMetric.NET_EXTERNAL_FLOW,
        FactMetric.PRICE_CONTRIBUTION, FactMetric.CLOSE_CHANGE, FactMetric.TWR)
    private val changePeriodMetrics = setOf(FactMetric.COMPARISON_FROM, FactMetric.CLOSE_FROM, FactMetric.CLOSE_TO, FactMetric.TWR_FROM)

    // Guard recurring unsupported claims, not a general semantic proof of free text.
    private val stability = Regex("""изменений (?:нет|не (?:видно|выявлено|обнаружено))|не изменил[аио]?сь|без изменений""")
    private val missingBaseline = Regex("""(?:предыдущ|сопоставим)[а-яё ]{1,60}(?:нет|отсутству)|нет (?:предыдущ|сопоставим)""")

    private class Rejected(val failure: ValidationFailure) : RuntimeException(null, null, false, false)

    private data class Location(val section: String, val ordinal: Int? = null) {
        fun reject(code: String): Nothing = throw Rejected(ValidationFailure(code, section, ordinal))
    }

    fun validate(request: DecisionRequest, candidate: DecisionSet): DecisionSet? =
        validateDetailed(request, candidate).value

    fun validateDetailed(request: DecisionRequest, candidate: DecisionSet): ValidationResult = try {
        ValidationResult(checked(request, candidate), null)
    } catch (rejected: Rejected) {
        ValidationResult(null, rejected.failure)
    }

    private fun checked(request: DecisionRequest, candidate: DecisionSet): DecisionSet {
        val factsById = request.facts.associateBy { it.id }
        if (factsById.size != request.facts.size) Location("input").reject("DUPLICATE_FACT")
        val allowedInstrumentRefs = (request.facts.mapNotNull { it.instrumentRef } +
            request.screenedCandidates.map { it.instrumentRef }).toSet()
        if (request.instrumentCodes.keys.any { it !in allowedInstrumentRefs } ||
            request.instrumentCodes.values.any { it.isNotEmpty() && !instrumentCode.matches(it) }
        ) Location("input").reject("INVALID_CODES")
        if (candidate.headline.size !in 1..2) Location("headline").reject("HEADLINE_COUNT")
        if (candidate.changes.size > 5) Location("changes").reject("ITEM_COUNT")
        if (candidate.watch.size > 3) Location("watch").reject("ITEM_COUNT")
        if (candidate.trades.size > 3) Location("trades").reject("ITEM_COUNT")
        if (candidate.review.size > 6) Location("review").reject("ITEM_COUNT")
        val accounts = request.facts.filter { it.metric == FactMetric.TOTAL }.mapNotNull { it.accountRef }.toSet()
        val compared = request.facts.filter { it.metric == FactMetric.FLOW_ADJUSTED_CHANGE }.mapNotNull { it.accountRef }.toSet()
        val comparable = accounts.isNotEmpty() && compared.containsAll(accounts)
        if (candidate.noMaterialChange) {
            if (candidate.changes.isNotEmpty() || candidate.watch.isNotEmpty() || candidate.trades.isNotEmpty())
                Location("headline").reject("INCONSISTENT_CHANGE")
            if (!comparable) Location("headline").reject("NO_BASELINE")
        }
        val texts = mutableSetOf<String>()
        fun Location.checkText(statement: EvidenceStatement): EvidenceStatement {
            val text = statement.text.trim().lowercase().replace(Regex("""\s+"""), " ")
            if (!texts.add(text)) reject("DUPLICATE_TEXT")
            if (section == "headline" && !candidate.noMaterialChange && stability.containsMatchIn(text)) reject("STABILITY_CLAIM")
            if (comparable && missingBaseline.containsMatchIn(text)) reject("BASELINE_CLAIM")
            return validateStatement(statement, factsById, request.instrumentCodes)
        }
        val headline = candidate.headline.mapIndexed { index, statement ->
            Location("headline", index + 1).checkText(statement)
        }
        val changes = candidate.changes.mapIndexed { index, statement ->
            val location = Location("changes", index + 1)
            val valid = location.checkText(statement)
            val cited = factReference.findAll(valid.text).map { factsById.getValue(it.value.drop(1).dropLast(1)) }.toList()
            val evidenceFacts = valid.evidence.map(factsById::getValue)
            val hasChangeEvidence = evidenceFacts.any { it.metric in changeMetrics }
            val citesChangePeriodOnly = cited.isNotEmpty() && cited.all { it.metric in changePeriodMetrics }
            if (!hasChangeEvidence || (cited.none { it.metric in changeMetrics } && !citesChangePeriodOnly))
                location.reject("CHANGE_EVIDENCE")
            valid
        }
        val seen = mutableSetOf<String>()
        val watch = candidate.watch.mapIndexed { index, entry ->
            val location = Location("watch", index + 1)
            if (entry.instrumentRef !in allowedInstrumentRefs) location.reject("UNKNOWN_INSTRUMENT")
            if (!seen.add(entry.instrumentRef)) location.reject("DUPLICATE_INSTRUMENT")
            val evidence = listOf(entry.reason, entry.counterArgument, entry.uncertainty).flatMap { it.evidence }
            if (evidence.mapNotNull { factsById[it]?.accountRef }.distinct().size > 1) location.reject("CROSS_ACCOUNT")
            WatchEntry(
                entry.instrumentRef,
                location.validateStatement(entry.reason, factsById, request.instrumentCodes, entry.instrumentRef),
                location.validateStatement(entry.counterArgument, factsById, request.instrumentCodes),
                location.validateStatement(entry.uncertainty, factsById, request.instrumentCodes),
            )
        }
        val review = candidate.review.mapIndexed { index, decision ->
            Location("review", index + 1).validateReview(decision, request, factsById)
        }
        return DecisionSet(
            candidate.noMaterialChange,
            immutable(headline),
            immutable(changes),
            immutable(watch),
            immutable(candidate.trades),
            immutable(review),
        )
    }

    private fun Location.validateReview(
        decision: ReviewDecision,
        request: DecisionRequest,
        factsById: Map<String, Fact>,
    ): ReviewDecision {
        val allowed = request.instrumentCodes.keys
        if (decision.instrumentRef !in allowed) reject("UNKNOWN_INSTRUMENT")
        val incoming = decision.replacementInstrumentRef
        if (decision.action == ReviewAction.REPLACE) {
            if (incoming == null || incoming == decision.instrumentRef || incoming !in request.candidateInstrumentRefs) reject("INVALID_REPLACEMENT")
        } else if (incoming != null) reject("INVALID_REPLACEMENT")
        val isCandidate = decision.instrumentRef in request.candidateInstrumentRefs
        val isHeld = decision.instrumentRef in request.heldInstrumentRefs
        val screened = request.screenedCandidates.firstOrNull {
            it.instrumentRef == decision.instrumentRef && it.accountRef == decision.accountRef
        }
        val screenedEvidence = request.screenedCandidates
            .filter { it.instrumentRef == decision.instrumentRef && it.accountRef == decision.accountRef }
            .flatMap { it.evidence }
            .associateBy { it.id }
        val isScreened = screened != null
        if (screened?.coverage == ReviewCoverage.UNAVAILABLE) reject("UNAVAILABLE_CANDIDATE")
        if (decision.action == ReviewAction.BUY && isCandidate) {
            if (screened != null && screened.coverage != ReviewCoverage.VERIFIED) reject("UNADMITTED_ACTION")
        }
        when (decision.action) {
            ReviewAction.BUY -> if (!isHeld && !isCandidate) reject("UNADMITTED_ACTION")
            ReviewAction.WATCH -> if (!isHeld && !isCandidate && !isScreened) reject("UNADMITTED_ACTION")
            ReviewAction.HOLD, ReviewAction.SELL, ReviewAction.REBALANCE, ReviewAction.REPLACE ->
                if (!isHeld) reject("UNADMITTED_ACTION")
        }
        val statements = listOf(decision.reason, decision.counterArgument, decision.uncertainty)
        val validated = statements.mapIndexed { index, statement ->
            validateStatement(statement, factsById, request.instrumentCodes,
                decision.instrumentRef.takeIf { index == 0 }, screenedEvidence)
        }
        val evidence = validated.flatMap { it.evidence }.mapNotNull { id ->
            factsById[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
                ?: screenedEvidence[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
        }
        if (evidence.mapNotNull { it.accountRef }.distinct().any { it != decision.accountRef }) reject("CROSS_ACCOUNT")
        if (decision.action == ReviewAction.REPLACE) {
            val replacementFacts = evidence.filter { it.instrumentRef == incoming }
            if (replacementFacts.isEmpty() || evidence.none { it.instrumentRef == decision.instrumentRef }) reject("INVALID_REPLACEMENT")
        }
        return decision.copy(reason = validated[0], counterArgument = validated[1], uncertainty = validated[2])
    }

    private data class ReviewScope(val accountRef: String?, val instrumentRef: String?)

    private fun Location.validateStatement(
        statement: EvidenceStatement,
        factsById: Map<String, Fact>,
        codesByInstrument: Map<String, String>,
        requiredInstrumentRef: String? = null,
        screenedEvidence: Map<String, ReviewEvidence> = emptyMap(),
    ): EvidenceStatement {
        if (statement.evidence.size !in 1..12) reject("EVIDENCE_COUNT")
        val evidence = statement.evidence.distinct().map { id ->
            factsById[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
                ?: screenedEvidence[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
                ?: reject("UNKNOWN_FACT")
        }
        if (evidence.mapNotNull { it.accountRef }.distinct().size > 1) reject("CROSS_ACCOUNT")
        if (requiredInstrumentRef != null && evidence.none { it.instrumentRef == requiredInstrumentRef }) reject("WRONG_INSTRUMENT")
        if (statement.text.length !in 1..300 || statement.text.isBlank() || !wellFormedPlainText(statement.text)) reject("INVALID_TEXT")
        val refs = factReference.findAll(statement.text).map { it.value.substring(1, it.value.length - 1) }.toList()
        if (refs.any { it !in statement.evidence }) reject("UNCITED_REFERENCE")
        var residual = factReference.replace(statement.text, "")
        if ('[' in residual || ']' in residual) reject("INVALID_REFERENCE")
        val codeTexts = evidence.mapNotNull { it.instrumentRef?.let(codesByInstrument::get)?.takeIf(instrumentCode::matches) }.distinct()
        val accountRefs = evidence.mapNotNull { it.accountRef }.distinct()
        for (code in codeTexts + accountRefs) {
            // A final period is punctuation. A dot inside a symbol or decimal is part of the token.
            val pattern = Regex("""(?<![\p{L}\p{N}_./-])${Regex.escape(code)}(?![\p{L}\p{N}_/-]|\.(?!\s|$))""")
            residual = pattern.replace(residual, " ")
        }
        if (number.containsMatchIn(residual)) reject("UNSUPPORTED_NUMBER")
        if (!hasRussianProse(residual)) reject("MISSING_PROSE")
        return EvidenceStatement(statement.text, immutable(if (section == "review") statement.evidence else statement.evidence.distinct()))
    }

    internal fun validTradeText(request: DecisionRequest, idea: ru.enzolu.invest.domain.digest.TradeIdea): Boolean {
        val facts = request.facts.associateBy { it.id }
        return try {
            idea.statements.all { statement ->
                if ('<' in statement.text || '>' in statement.text) return@all false
                Location("trades").validateStatement(statement, facts, request.instrumentCodes,
                    idea.instrumentRef.takeIf { statement == idea.reason || statement == idea.business })
                statement.evidence.all { id ->
                    val fact = facts.getValue(id)
                    (fact.accountRef == null || fact.accountRef == idea.accountRef) &&
                        (fact.instrumentRef == null || fact.instrumentRef == idea.instrumentRef)
                }
            }
        } catch (_: Rejected) {
            false
        }
    }

    /** Conservative Cyrillic-script gate, not full language identification. */
    private fun hasRussianProse(value: String): Boolean =
        Regex("[А-Яа-яЁё]{2,}").containsMatchIn(value)

    private fun wellFormedPlainText(value: String): Boolean {
        var index = 0
        while (index < value.length) {
            val character = value[index]
            when {
                character.isHighSurrogate() -> {
                    if (index + 1 >= value.length || !value[index + 1].isLowSurrogate()) return false
                    index += 2
                    continue
                }
                character.isLowSurrogate() -> return false
                Character.getType(character) == Character.CONTROL.toInt() -> return false
                Character.getType(character) == Character.FORMAT.toInt() -> return false
            }
            index++
        }
        return true
    }

    private fun <T> immutable(values: List<T>): List<T> = Collections.unmodifiableList(ArrayList(values))
}
