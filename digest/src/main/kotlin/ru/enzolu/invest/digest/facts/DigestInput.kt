package ru.enzolu.invest.digest.facts

import java.time.LocalDate
import java.util.Collections
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.decision.CandidateBuyContext
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.PolicyContext
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.port.MacroEvent

/** Local analyses stay in digest and are not included in a provider or storage projection. */
data class DigestInput(
    val sheet: FactSheet,
    val policy: InvestmentPolicy?,
    val analyses: Map<String, AccountAnalysis>,
    val research: DigestResearch = DigestResearch(),
    internal val reusedResearchAt: java.time.Instant? = null,
    internal val reviewed: Set<InstrumentUid> = emptySet(),
    internal val testPreview: Boolean = false,
    internal val instrumentUids: Map<String, InstrumentUid> = emptyMap(),
    internal val previousRecommendations: List<ru.enzolu.invest.domain.digest.Recommendation> = emptyList(),
    internal val recommendations: List<ru.enzolu.invest.domain.digest.RecommendationDraft> = emptyList(),
    internal val tradeCloses: List<ru.enzolu.invest.domain.digest.TradeClose> = emptyList(),
    internal val tradeTriggers: List<ru.enzolu.invest.domain.digest.TradeTrigger> = emptyList(),
    internal val tradeSessions: Map<InstrumentUid, List<ru.enzolu.invest.analytics.policy.MainSessionRange>> = emptyMap(),
    internal val tradeReviews: List<ru.enzolu.invest.domain.digest.TradeReview> = emptyList(),
    internal val executedBuys: List<ru.enzolu.invest.domain.digest.ExecutedBuy> = emptyList(),
    internal val dividendCoverage: Set<InstrumentUid> = emptySet(),
    internal val tradeEvents: Map<InstrumentUid, List<ru.enzolu.invest.analytics.policy.ConfirmedEvent>> = emptyMap(),
    internal val tradeNotices: List<String> = emptyList(),
    internal val calendarEvents: List<MacroEvent> = emptyList(),
    /** Candidate contexts are admitted only after exact identity and evidence checks. */
    internal val candidateBuyContexts: Map<String, CandidateBuyContext> = emptyMap(),
) {
    /** Add local candidate contexts after the portfolio sheet is built. */
    fun withCandidateBuyContexts(contexts: Map<String, CandidateBuyContext>): DigestInput =
        copy(candidateBuyContexts = contexts)
}

/** Exact observations bind verification to values and dates, even if a different sheet reuses IDs. */
class DigestResearch internal constructor(
    val lines: List<String> = emptyList(),
    internal val verified: Set<Fact> = emptySet(),
    internal val withheld: Set<Fact> = emptySet(),
)

/** A dated curve can lag until the next publication, but not beyond the previous main session. */
internal fun Fact.isStaleMoexObservation(today: LocalDate, expectedClose: LocalDate): Boolean =
    source == FactSource.MOEX_ISS && when (metric) {
        FactMetric.INDEX_CLOSE -> date < expectedClose
        FactMetric.CURVE_YIELD -> date < MarketCalendar.previousTradingDay(today)
        else -> false
    }

internal const val RECOVERED = "RECOVERED"

/** Model projection contains only current eligible portfolio facts and dated market observations. */
fun DigestInput.modelRequest(): DecisionRequest? {
    val sheet = sheet
    if (!sheet.commentaryAllowed) return null
    val allowedAccounts = sheet.accounts.filter { it.type != ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA }
    val currentAccountRefs = allowedAccounts.filter { account ->
        account.snapshotDate == sheet.date && account.issues.isEmpty()
    }.map { it.ref }.toSet()
    val expectedIndexDate = MarketCalendar.expectedCloseDate(sheet.capturedAt)
    fun scoped(fact: Fact): Boolean = fact.accountRef in currentAccountRefs &&
        (fact.instrumentRef == null || sheet.accounts.any { account ->
            account.ref == fact.accountRef && account.holdings.any {
                it.instrumentRef == fact.instrumentRef && fact.id in it.factIds
            }
        })
    val eligible = sheet.facts.filter {
        it !in research.withheld && !it.metric.localOnly && it.dimension != RECOVERED && it.metric != FactMetric.EFFECTIVE_DATE
    }.filter { fact ->
        when (fact.source) {
            FactSource.POLICY -> false
            FactSource.TINVEST -> scoped(fact) && fact.date <= sheet.date
            FactSource.CALC -> scoped(fact) && when (fact.metric) {
                FactMetric.CLOSE_CHANGE -> fact.date == expectedIndexDate
                FactMetric.EVENT_AMOUNT -> fact.date > sheet.date && fact.date <= sheet.date.plusDays(14)
                else -> fact.date == sheet.date
            }
            FactSource.MOEX_ISS -> fact.date <= sheet.date && when (fact.metric) {
                FactMetric.CLOSE_FROM -> scoped(fact) && fact.date == MarketCalendar.previousTradingDay(expectedIndexDate)
                FactMetric.CLOSE_TO -> scoped(fact) && fact.date == expectedIndexDate
                FactMetric.EVENT_DATE -> fact.instrumentRef != null && scoped(fact) &&
                    (fact.value as? FactValue.Day)?.date?.let { it > sheet.date && it <= sheet.date.plusDays(14) } == true
                FactMetric.INDEX_CLOSE -> fact.date == expectedIndexDate
                else -> !fact.isStaleMoexObservation(sheet.date, expectedIndexDate)
            }
            FactSource.CBR -> fact.date <= sheet.date
        }
    }
    val highlights = eligible.highlights()
    val observations = eligible.filter { it.metric !in RANKED || it.id in highlights }
    val effectiveDates = sheet.facts.filter { it.metric == FactMetric.EFFECTIVE_DATE }.filter { effective ->
        observations.any { observation ->
            observation.source == effective.source && observation.date == effective.date &&
                observation.accountRef == effective.accountRef && observation.instrumentRef == effective.instrumentRef &&
                observation.dimension == effective.dimension
        }
    }
    val candidateFacts = candidateBuyContexts.values.flatMap { it.facts }
        .filter { !it.metric.localOnly && it.date <= sheet.date }
    val currentFacts = observations + effectiveDates + candidateFacts
    val codePattern = Regex("[A-Z0-9_./-]{1,32}")
    val instrumentsWithFacts = currentFacts.mapNotNull(Fact::instrumentRef).toSet()
    val codeMap = sheet.instruments.asSequence()
        .filter { it.ref in instrumentsWithFacts }
        .associate { it.ref to it.code.takeIf(codePattern::matches).orEmpty() }
    val policy = policy ?: return null
    val candidateCodes = candidateBuyContexts.values.associate { it.binding.instrumentRef to it.binding.code }
    val immutableCodes = Collections.unmodifiableMap(LinkedHashMap(codeMap + candidateCodes))
    val immutableAllocation = Collections.unmodifiableMap(LinkedHashMap(policy.strategic.allocation))
    return DecisionRequest(
        facts = Collections.unmodifiableList(ArrayList(currentFacts)),
        instrumentCodes = immutableCodes,
        rechecked = Collections.unmodifiableSet(observations.filter { it in research.verified }.map { it.id }.toSet()),
        policy = PolicyContext(policy.status, immutableAllocation, policy.strategic.maxDrawdownAlert),
    )
}

// v2 covers the three largest absolute moves of each kind per account, not the whole price table.
private val RANKED = setOf(FactMetric.PRICE_CONTRIBUTION, FactMetric.CLOSE_CHANGE)
internal fun List<Fact>.highlights(): Set<String> = filter { it.metric in RANKED }
    .groupBy { it.accountRef to it.metric }.values.flatMap { group ->
        group.sortedByDescending { (it.value as FactValue.Decimal).amount.abs() }.take(3).map { it.id }
    }.toSet()
