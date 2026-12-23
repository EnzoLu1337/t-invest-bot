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

    fun validate(request: DecisionRequest, candidate: DecisionSet): DecisionSet? {
        val factsById = request.facts.associateBy { it.id }
        if (factsById.size != request.facts.size) return null
        val allowedInstrumentRefs = (request.facts.mapNotNull { it.instrumentRef } +
            request.screenedCandidates.map { it.instrumentRef }).toSet()
        if (request.instrumentCodes.keys.any { it !in allowedInstrumentRefs } ||
            request.instrumentCodes.values.any { it.isNotEmpty() && !instrumentCode.matches(it) }
        ) return null
        if (candidate.headline.size !in 1..2 || candidate.changes.size > 5 || candidate.watch.size > 3 ||
            candidate.trades.size > 3 || candidate.review.size > 6) return null
        val accounts = request.facts.filter { it.metric == FactMetric.TOTAL }.mapNotNull { it.accountRef }.toSet()
        val compared = request.facts.filter { it.metric == FactMetric.FLOW_ADJUSTED_CHANGE }.mapNotNull { it.accountRef }.toSet()
        val comparable = accounts.isNotEmpty() && compared.containsAll(accounts)
        if (candidate.noMaterialChange) {
            if (candidate.changes.isNotEmpty() || candidate.watch.isNotEmpty() || candidate.trades.isNotEmpty()) return null
            if (!comparable) return null
        }
        val statements = candidate.headline + candidate.changes
        val texts = statements.map { it.text.trim().lowercase().replace(Regex("""\s+"""), " ") }
        val headlineTexts = candidate.headline.map { it.text.trim().lowercase().replace(Regex("""\s+"""), " ") }
        if (texts.distinct().size != texts.size) return null
        if (!candidate.noMaterialChange && headlineTexts.any(stability::containsMatchIn)) return null
        if (comparable && texts.any(missingBaseline::containsMatchIn)) return null
        if (candidate.watch.any { it.instrumentRef !in allowedInstrumentRefs } ||
            candidate.watch.map { it.instrumentRef }.distinct().size != candidate.watch.size
        ) return null

        val headline = candidate.headline.map {
            validateStatement(it, factsById, request.instrumentCodes) ?: return null
        }
        val changes = candidate.changes.map { statement ->
            val valid = validateStatement(statement, factsById, request.instrumentCodes) ?: return null
            val cited = factReference.findAll(valid.text).map { factsById.getValue(it.value.drop(1).dropLast(1)) }.toList()
            val evidenceFacts = valid.evidence.map(factsById::getValue)
            val hasChangeEvidence = evidenceFacts.any { it.metric in changeMetrics }
            val citesChangePeriodOnly = cited.isNotEmpty() && cited.all { it.metric in changePeriodMetrics }
            if (!hasChangeEvidence || (cited.none { it.metric in changeMetrics } && !citesChangePeriodOnly)) return null
            valid
        }
        val watch = candidate.watch.map { entry ->
            val evidence = listOf(entry.reason, entry.counterArgument, entry.uncertainty).flatMap { it.evidence }
            if (evidence.mapNotNull { factsById[it]?.accountRef }.distinct().size > 1) return null
            WatchEntry(
                entry.instrumentRef,
                validateStatement(entry.reason, factsById, request.instrumentCodes, entry.instrumentRef) ?: return null,
                validateStatement(entry.counterArgument, factsById, request.instrumentCodes) ?: return null,
                validateStatement(entry.uncertainty, factsById, request.instrumentCodes) ?: return null,
            )
        }
        val review = candidate.review.map { decision ->
            validateReview(decision, request, factsById) ?: return null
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

    private fun validateReview(
        decision: ReviewDecision,
        request: DecisionRequest,
        factsById: Map<String, Fact>,
    ): ReviewDecision? {
        val allowed = request.instrumentCodes.keys
        if (decision.instrumentRef !in allowed) return null
        val incoming = decision.replacementInstrumentRef
        if (decision.action == ReviewAction.REPLACE) {
            if (incoming == null || incoming == decision.instrumentRef || incoming !in request.candidateInstrumentRefs) return null
        } else if (incoming != null) return null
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
        if (screened?.coverage == ReviewCoverage.UNAVAILABLE) return null
        if (decision.action == ReviewAction.BUY && isCandidate) {
            if (screened != null && screened.coverage != ReviewCoverage.VERIFIED) return null
        }
        when (decision.action) {
            ReviewAction.BUY -> if (!isHeld && !isCandidate) return null
            ReviewAction.WATCH -> if (!isHeld && !isCandidate && !isScreened) return null
            ReviewAction.HOLD, ReviewAction.SELL, ReviewAction.REBALANCE, ReviewAction.REPLACE ->
                if (!isHeld) return null
        }
        val statements = listOf(decision.reason, decision.counterArgument, decision.uncertainty)
        val validated = statements.mapIndexed { index, statement ->
            validateReviewStatement(statement, factsById, screenedEvidence, request.instrumentCodes,
                decision.instrumentRef.takeIf { index == 0 }) ?: return null
        }
        val evidence = validated.flatMap { it.evidence }.mapNotNull { id ->
            factsById[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
                ?: screenedEvidence[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
        }
        if (evidence.mapNotNull { it.accountRef }.distinct().any { it != decision.accountRef }) return null
        if (decision.action == ReviewAction.REPLACE) {
            val replacementFacts = evidence.filter { it.instrumentRef == incoming }
            if (replacementFacts.isEmpty() || evidence.none { it.instrumentRef == decision.instrumentRef }) return null
        }
        return decision.copy(reason = validated[0], counterArgument = validated[1], uncertainty = validated[2])
    }

    private data class ReviewScope(val accountRef: String?, val instrumentRef: String?)

    private fun validateReviewStatement(
        statement: EvidenceStatement,
        factsById: Map<String, Fact>,
        screenedEvidence: Map<String, ReviewEvidence>,
        codesByInstrument: Map<String, String>,
        requiredInstrumentRef: String? = null,
    ): EvidenceStatement? {
        if (statement.evidence.size !in 1..12) return null
        val evidence = statement.evidence.distinct().map { id ->
            factsById[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
                ?: screenedEvidence[id]?.let { ReviewScope(it.accountRef, it.instrumentRef) }
                ?: return null
        }
        if (evidence.mapNotNull { it.accountRef }.distinct().size > 1) return null
        if (requiredInstrumentRef != null && evidence.none { it.instrumentRef == requiredInstrumentRef }) return null
        if (statement.text.length !in 1..300 || statement.text.isBlank() || !wellFormedPlainText(statement.text)) return null
        val refs = factReference.findAll(statement.text).map { it.value.substring(1, it.value.length - 1) }.toList()
        if (refs.any { it !in statement.evidence }) return null
        var residual = factReference.replace(statement.text, "")
        if ('[' in residual || ']' in residual) return null
        val codeTexts = evidence.mapNotNull { it.instrumentRef?.let(codesByInstrument::get) }.distinct()
        val accountRefs = evidence.mapNotNull { it.accountRef }.distinct()
        for (code in codeTexts + accountRefs) {
            val pattern = Regex("(?<![\\p{L}\\p{N}_./-])${Regex.escape(code)}(?![\\p{L}\\p{N}_./-])")
            residual = pattern.replace(residual, " ")
        }
        if (number.containsMatchIn(residual) || !hasRussianProse(residual)) return null
        return EvidenceStatement(statement.text, immutable(statement.evidence))
    }

    internal fun validTradeText(request: DecisionRequest, idea: ru.enzolu.invest.domain.digest.TradeIdea): Boolean {
        val facts = request.facts.associateBy { it.id }
        return idea.statements.all { statement ->
            '<' !in statement.text && '>' !in statement.text &&
                validateStatement(statement, facts, request.instrumentCodes,
                idea.instrumentRef.takeIf { statement == idea.reason || statement == idea.business }) != null &&
                statement.evidence.all { id ->
                    val fact = facts.getValue(id)
                    (fact.accountRef == null || fact.accountRef == idea.accountRef) &&
                        (fact.instrumentRef == null || fact.instrumentRef == idea.instrumentRef)
                }
        }
    }

    private fun validateStatement(
        statement: EvidenceStatement,
        factsById: Map<String, Fact>,
        codesByInstrument: Map<String, String>,
        requiredInstrumentRef: String? = null,
    ): EvidenceStatement? {
        val facts = referencedFacts(statement, factsById) ?: return null
        if (facts.mapNotNull { it.accountRef }.distinct().size > 1) return null
        if (requiredInstrumentRef != null && facts.none { it.instrumentRef == requiredInstrumentRef }) return null
        if (statement.text.length !in 1..300 || statement.text.isBlank() || !wellFormedPlainText(statement.text)) return null
        val evidence = statement.evidence.distinct()
        if (evidence.size !in 1..12) return null

        val refs = factReference.findAll(statement.text).map { it.value.substring(1, it.value.length - 1) }.toList()
        if (refs.any { it !in evidence }) return null
        val codeTexts = facts.mapNotNull { fact ->
            fact.instrumentRef?.let(codesByInstrument::get)?.takeIf(instrumentCode::matches)
        }.distinct()
        val accountRefs = facts.mapNotNull { it.accountRef }.distinct()
        var residual = factReference.replace(statement.text, "")
        if ('[' in residual || ']' in residual) return null
        for (code in codeTexts + accountRefs) {
            val pattern = Regex("(?<![\\p{L}\\p{N}_./-])${Regex.escape(code)}(?![\\p{L}\\p{N}_./-])")
            residual = pattern.replace(residual, " ")
        }
        if (number.containsMatchIn(residual) || !hasRussianProse(residual)) return null
        return EvidenceStatement(statement.text, immutable(evidence))
    }

    private fun referencedFacts(
        statement: EvidenceStatement,
        factsById: Map<String, Fact>,
    ): List<ru.enzolu.invest.domain.digest.Fact>? {
        if (statement.evidence.size !in 1..12) return null
        return statement.evidence.map { factsById[it] ?: return null }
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
