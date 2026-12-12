package ru.enzolu.invest.digest.facts

import java.time.LocalDate
import java.util.Collections
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.domain.digest.DecisionRequest
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.PolicyContext
import ru.enzolu.invest.domain.policy.InvestmentPolicy

/** Local analyses stay in digest and are not included in a provider or storage projection. */
data class DigestInput(
    val sheet: FactSheet,
    val policy: InvestmentPolicy?,
    val analyses: Map<String, AccountAnalysis>,
)

/** A dated curve can lag until the next publication, but not beyond the previous weekday. */
internal fun Fact.isStaleMoexObservation(today: LocalDate, expectedClose: LocalDate): Boolean =
    source == FactSource.MOEX_ISS && when (metric) {
        FactMetric.INDEX_CLOSE -> date < expectedClose
        FactMetric.CURVE_YIELD -> date < MarketCalendar.previousTradingDay(today)
        else -> false
    }

/** Model projection contains only current eligible portfolio facts and dated market observations. */
fun DigestInput.modelRequest(): DecisionRequest? {
    val sheet = sheet
    if (!sheet.commentaryAllowed) return null
    val allowedAccounts = sheet.accounts.filter { it.type != ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA }
    val currentAccountRefs = allowedAccounts.filter { account ->
        account.snapshotDate == sheet.date && account.issues.isEmpty()
    }.map { it.ref }.toSet()
    val expectedIndexDate = MarketCalendar.expectedCloseDate(sheet.capturedAt)
    val observations = sheet.facts.filter { it.metric != FactMetric.EFFECTIVE_DATE }.filter { fact ->
        when (fact.source) {
            FactSource.TINVEST, FactSource.CALC -> fact.accountRef in currentAccountRefs &&
                (fact.instrumentRef == null || sheet.instruments.any { it.ref == fact.instrumentRef } &&
                    sheet.accounts.any { account -> account.ref in currentAccountRefs &&
                        account.holdings.any { it.instrumentRef == fact.instrumentRef && fact.id in it.factIds }
                    })
            FactSource.MOEX_ISS -> fact.date <= sheet.date && when (fact.metric) {
                FactMetric.INDEX_CLOSE -> fact.date == expectedIndexDate
                else -> !fact.isStaleMoexObservation(sheet.date, expectedIndexDate)
            }
            FactSource.CBR -> fact.date <= sheet.date
        }
    }
    val effectiveDates = sheet.facts.filter { it.metric == FactMetric.EFFECTIVE_DATE }.filter { effective ->
        observations.any { observation ->
            observation.source == effective.source && observation.date == effective.date &&
                observation.accountRef == effective.accountRef && observation.instrumentRef == effective.instrumentRef &&
                observation.dimension == effective.dimension
        }
    }
    val currentFacts = observations + effectiveDates
    val codePattern = Regex("[A-Z0-9_./-]{1,32}")
    val instrumentsWithFacts = currentFacts.mapNotNull(Fact::instrumentRef).toSet()
    val codeMap = sheet.instruments.asSequence()
        .filter { it.ref in instrumentsWithFacts }
        .associate { it.ref to it.code.takeIf(codePattern::matches).orEmpty() }
    val policy = policy ?: return null
    val immutableCodes = Collections.unmodifiableMap(LinkedHashMap(codeMap))
    val immutableAllocation = Collections.unmodifiableMap(LinkedHashMap(policy.strategic.allocation))
    return DecisionRequest(
        facts = Collections.unmodifiableList(ArrayList(currentFacts)),
        instrumentCodes = immutableCodes,
        policy = PolicyContext(policy.status, immutableAllocation, policy.strategic.maxDrawdownAlert),
    )
}
