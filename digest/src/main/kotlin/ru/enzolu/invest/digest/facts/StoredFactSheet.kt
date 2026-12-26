package ru.enzolu.invest.digest.facts

import java.time.Instant
import java.time.LocalDate
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.consistency.TotalMismatch
import ru.enzolu.invest.analytics.consistency.UnresolvedInstrument
import ru.enzolu.invest.analytics.policy.AllocationBreach
import ru.enzolu.invest.analytics.policy.CashBelowMinimum
import ru.enzolu.invest.analytics.policy.CorporateIssuerBreach
import ru.enzolu.invest.analytics.policy.DrawdownAlert
import ru.enzolu.invest.analytics.policy.FloaterShareBreach
import ru.enzolu.invest.analytics.policy.ForbiddenFeatureHeld
import ru.enzolu.invest.analytics.policy.IlliquidHeld
import ru.enzolu.invest.analytics.policy.LimitBreach
import ru.enzolu.invest.analytics.policy.QualifiedOnlyHeld
import ru.enzolu.invest.analytics.policy.RatingBelowMinimum
import ru.enzolu.invest.analytics.policy.RatingUnknownHeld
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.MarketOverview
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource
import ru.enzolu.invest.digest.analysis.PortfolioAnalysis
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.DigestHolding
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.InputIssue
import ru.enzolu.invest.domain.digest.MarketGap
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.policy.InvestmentPolicy
import ru.enzolu.invest.domain.price.PriceBasis
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.time.moscowDate

/** Assembles one stable, dated projection from already persisted portfolio and market observations. */
class StoredFactSheet internal constructor(
    private val stored: () -> List<StoredAccount>,
    private val analyze: (AccountSync, PolicyLoad, OverridesLoad, Instant, InstrumentActions?) -> AccountAnalysis,
    private val instrumentActions: InstrumentActionsSource,
    private val market: (Instant) -> MarketSnapshot,
    private val policy: PolicySource,
    private val overrides: OverridesSource,
    private val corporateCalendar: CorporateCalendar? = null,
    private val fundamentals: FundamentalsHistory? = null,
) {
    constructor(
        sync: PortfolioSync,
        analysis: PortfolioAnalysis,
        overview: MarketOverview,
        policy: PolicySource,
        overrides: OverridesSource,
        corporateCalendar: CorporateCalendar? = null,
        fundamentals: FundamentalsHistory? = null,
    ) : this(sync::storedAccounts, analysis::analyzeForDigest, analysis.instrumentActions, overview::snapshot,
        policy, overrides, corporateCalendar, fundamentals)

    fun build(now: Instant): DigestInput {
        val today = now.moscowDate()
        val storedAccounts = stored().asSequence()
            .filter { it.account.active && it.account.kind == AccountKind.REAL }
            .sortedBy { requireNotNull(it.account.id) { "Active stored account has no persisted id" } }
            .toList()
        val actions = instrumentActions.load()
        val policyLoad = policy.load()
        val overridesLoad = overrides.load()
        val policyValue = (policyLoad as? PolicyLoad.Loaded)?.policy
        val marketSnapshot = market(now)

        val rows = storedAccounts.map { storedAccount ->
            val snapshot = storedAccount.sync?.snapshot
            val future = snapshot != null && (snapshot.tradingDate > today || snapshot.takenAt > now)
            val usableSync = storedAccount.sync?.takeUnless { future }
            val analysis = usableSync?.let { analyze(it, policyLoad, overridesLoad, now, actions).forDigest() }
            AccountRow(storedAccount, usableSync, future, analysis)
        }

        val instrumentUids = rows.asSequence()
            .filter { it.stored.account.brokerType != BrokerAccountType.DFA }
            .mapNotNull { it.sync }
            .flatMap { sync ->
                sync.snapshot.positions.asSequence()
                    .filter { it.quantity.signum() != 0 }
                    .mapNotNull { position -> sync.instruments[position.instrumentUid]?.uid }
            }
            .distinct()
            .sortedBy(InstrumentUid::value)
            .toList()
        val instrumentRefs = instrumentUids.mapIndexed { index, uid -> uid to "I${index + 1}" }.toMap()
        val instrumentsByUid = rows.asSequence().filter { it.stored.account.brokerType != BrokerAccountType.DFA }
            .mapNotNull { it.sync }.flatMap { it.instruments.values.asSequence() }
            .distinctBy { it.uid }.associateBy { it.uid }
        val instruments = instrumentUids.map { uid ->
            val instrument = instrumentsByUid.getValue(uid)
            DigestInstrument(instrumentRefs.getValue(uid), instrument.ticker, instrument.name)
        }
        val currentFundamentals = fundamentals?.recent(instrumentUids.toSet(), now).orEmpty().mapNotNull { (uid, samples) ->
            val sample = samples.firstOrNull()?.takeIf { it.checkedAt <= now && it.week == FinancialObservation.weekOf(now) }
                ?: return@mapNotNull null
            val pe = sample.figures.pe?.takeIf { it.signum() > 0 }
            val dividendYield = sample.figures.dividendYield?.takeIf { it.signum() > 0 }
            if (pe == null && dividendYield == null && sample.figures.consensus == null) return@mapNotNull null
            uid to sample
        }.toMap()

        val candidates = mutableListOf<Candidate>()
        val accountRows = rows.mapIndexed { index, row ->
            val ref = "A${index + 1}"
            val issues = accountIssues(row, today, policyValue)
            row.sync?.takeIf { it.account.brokerType != BrokerAccountType.DFA && !row.future }?.let { sync ->
                val snapshot = sync.snapshot
                val snapshotDate = snapshot.tradingDate
                snapshot.observedTotalValue?.let { total ->
                    candidates += Candidate(
                        FactMetric.TOTAL, FactValue.Decimal(total.amount, FactUnit.MONEY, total.currency),
                        FactSource.TINVEST, snapshotDate, snapshot.takenAt, accountRef = ref,
                    )
                }
                snapshot.observedCash?.let { cash ->
                    candidates += Candidate(
                        FactMetric.CASH, FactValue.Decimal(cash.amount, FactUnit.MONEY, cash.currency),
                        FactSource.TINVEST, snapshotDate, snapshot.takenAt, accountRef = ref,
                    )
                }
            }
            AccountBuild(row, ref, issues.toMutableSet())
        }

        accountRows.forEach { accountRow ->
            val sync = accountRow.row.sync ?: return@forEach
            if (sync.account.brokerType == BrokerAccountType.DFA || accountRow.row.future) return@forEach
            sync.snapshot.positions.filter { it.quantity.signum() != 0 }.forEach { position ->
                val instrument = sync.instruments[position.instrumentUid]
                val fundamental = currentFundamentals[position.instrumentUid]
                val ref = instrumentRefs[position.instrumentUid]
                if (instrument?.type == ru.enzolu.invest.domain.instrument.InstrumentType.SHARE && fundamental != null && ref != null) {
                    val sample = fundamental
                    sample.figures.pe?.takeIf { it.signum() > 0 }?.let { pe ->
                        candidates += Candidate(
                            FactMetric.PE_RATIO, FactValue.Decimal(pe, FactUnit.RATIO), FactSource.TINVEST,
                            date = sample.checkedAt.moscowDate(), observedAt = sync.snapshot.takenAt,
                            accountRef = accountRow.ref, instrumentRef = ref, fetchedAt = sample.checkedAt,
                        )
                    }
                    sample.figures.dividendYield?.takeIf { it.signum() > 0 }?.let { yield ->
                        candidates += Candidate(
                            FactMetric.DIVIDEND_YIELD, FactValue.Decimal(yield, FactUnit.PERCENT), FactSource.TINVEST,
                            date = sample.checkedAt.moscowDate(), observedAt = sync.snapshot.takenAt,
                            accountRef = accountRow.ref, instrumentRef = ref, fetchedAt = sample.checkedAt,
                        )
                    }
                    sample.figures.consensus?.takeIf { forecast ->
                        !forecast.createdAt.isAfter(sample.checkedAt) &&
                            !forecast.prognosisDate.isBefore(forecast.createdAt.moscowDate())
                    }?.let { forecast ->
                        val forecastDate = forecast.createdAt.moscowDate()
                        val fetchedAt = sample.checkedAt
                        val observedAt = sync.snapshot.takenAt
                        fun add(metric: FactMetric, value: FactValue) {
                            candidates += Candidate(metric, value, FactSource.TINVEST, forecastDate, observedAt,
                                accountRow.ref, ref, fetchedAt = fetchedAt)
                        }
                        forecast.targetPrice?.let { add(FactMetric.CONSENSUS_TARGET_PRICE,
                            FactValue.Decimal(it, FactUnit.MONEY, forecast.currency)) }
                        forecast.targetLow?.let { add(FactMetric.CONSENSUS_TARGET_LOW,
                            FactValue.Decimal(it, FactUnit.MONEY, forecast.currency)) }
                        forecast.targetHigh?.let { add(FactMetric.CONSENSUS_TARGET_HIGH,
                            FactValue.Decimal(it, FactUnit.MONEY, forecast.currency)) }
                        add(FactMetric.CONSENSUS_BUY_COUNT, FactValue.Decimal(forecast.buy.toBigDecimal(), FactUnit.PIECES))
                        add(FactMetric.CONSENSUS_HOLD_COUNT, FactValue.Decimal(forecast.hold.toBigDecimal(), FactUnit.PIECES))
                        add(FactMetric.CONSENSUS_SELL_COUNT, FactValue.Decimal(forecast.sell.toBigDecimal(), FactUnit.PIECES))
                        add(FactMetric.CONSENSUS_RECOMMENDATION,
                            FactValue.Decimal(forecast.consensus.toBigDecimal(), FactUnit.PIECES))
                    }
                }
            }
        }

        val digestHoldings = mutableMapOf<Pair<String, InstrumentUid>, HoldingBuild>()
        accountRows.forEach { accountRow ->
            val sync = accountRow.row.sync
            if (sync == null) return@forEach
            val snapshot = sync.snapshot
            snapshot.positions.forEach positionLoop@{ position ->
                val instrument = sync.instruments[position.instrumentUid]
                val uid = position.instrumentUid
                val instrumentRef = if (position.quantity.signum() != 0 && instrument != null) instrumentRefs[uid] else null
                val label = when {
                    instrument != null -> "${instrument.ticker} ${instrument.name}"
                    sync.account.brokerType == BrokerAccountType.DFA -> "ЦФА"
                    else -> "Инструмент не найден в справочнике T-Invest"
                }
                val key = accountRow.ref to uid
                val dfa = sync.account.brokerType == BrokerAccountType.DFA
                digestHoldings[key] = HoldingBuild(
                    instrumentRef, label,
                    position.marketValue.takeIf { !dfa && position.currentPrice != null },
                    position.accruedInterest.takeUnless { dfa },
                )
                if (instrument == null && !dfa && material(position)) accountRow.issues += InputIssue.UNRESOLVED_HOLDING
                if (instrumentRef == null || dfa) return@positionLoop

                candidates += Candidate(
                    FactMetric.QUANTITY, FactValue.Decimal(position.quantity, FactUnit.PIECES), FactSource.TINVEST,
                    snapshot.tradingDate, snapshot.takenAt, accountRow.ref, instrumentRef,
                )
            }
        }

        val marketGaps = addMarketCandidates(marketSnapshot, now, candidates)
        addEffectiveDateCandidates(candidates)
        val orderedCandidates = candidates.sortedWith(CANDIDATE_ORDER)
        val facts = orderedCandidates.mapIndexedTo(mutableListOf()) { index, candidate -> candidate.toFact("F${index + 1}") }

        val digestAccounts = accountRows.map { accountRow ->
            val sync = accountRow.row.sync
            val snapshot = sync?.snapshot
            val ref = accountRow.ref
            val analysis = accountRow.row.analysis
            if (analysis != null && snapshot?.tradingDate == today && sync.account.brokerType != BrokerAccountType.DFA &&
                InputIssue.CONSISTENCY !in accountRow.issues) {
                AnalyticalFacts(facts, ref, analysis, instrumentRefs).append(now)
            }
            val scoped = facts.filter { it.accountRef == ref && !it.metric.localOnly }.groupBy { it.instrumentRef }
            val accountFacts = scoped[null].orEmpty().map { it.id }
            val holdingRows = digestHoldings.filterKeys { it.first == accountRow.ref }.entries
                .sortedBy { it.key.second.value }
                .map { (_, holding) ->
                    val factIds = holding.instrumentRef?.let { scoped[it] }.orEmpty().map { it.id }
                    DigestHolding(holding.instrumentRef, holding.label, factIds, holding.value, holding.accrued)
                }
            DigestAccount(
                ref = accountRow.ref,
                type = accountRow.row.stored.account.brokerType,
                snapshotDate = snapshot?.tradingDate,
                takenAt = snapshot?.takenAt,
                factIds = accountFacts,
                holdings = holdingRows,
                issues = accountRow.issues,
            )
        }
        val issueSet = accountRows.flatMap { it.issues }.toMutableSet()
        issueSet += marketGaps.map { it.issue }
        when (policyLoad) {
            is PolicyLoad.Missing -> issueSet += InputIssue.MISSING_POLICY
            is PolicyLoad.Invalid -> issueSet += InputIssue.INVALID_POLICY
            is PolicyLoad.Loaded -> Unit
        }
        if (overridesLoad is OverridesLoad.Invalid) issueSet += InputIssue.INVALID_OVERRIDES

        val currentResolvedHolding = accountRows.any { accountRow ->
            val sync = accountRow.row.sync
            sync != null && !accountRow.row.future && sync.snapshot.tradingDate == today &&
                sync.account.brokerType != BrokerAccountType.DFA && sync.snapshot.positions.any { position ->
                    position.quantity.signum() != 0 && sync.instruments.containsKey(position.instrumentUid)
                }
        }
        val portfolioRows = accountRows.filter { it.row.stored.account.brokerType != BrokerAccountType.DFA }
        if (portfolioRows.isEmpty()) issueSet += InputIssue.MISSING_PORTFOLIO
        else if (!currentResolvedHolding && portfolioRows.all { it.issues.isEmpty() }) {
            issueSet += InputIssue.NO_CURRENT_HOLDINGS
        }
        val commentaryAllowed = policyLoad is PolicyLoad.Loaded && overridesLoad !is OverridesLoad.Invalid &&
            currentResolvedHolding && portfolioRows.all { it.issues.isEmpty() }

        val accountRefsById = storedAccounts.mapIndexed { index, stored ->
            requireNotNull(stored.account.id) to digestAccounts[index].ref
        }.toMap()
        require(accountRefsById.size == storedAccounts.size)
        val input = DigestInput(
            accountRefsById = accountRefsById,
            sheet = FactSheet(
                date = today,
                capturedAt = now,
                accounts = digestAccounts,
                instruments = instruments,
                facts = facts,
                issues = issueSet,
                marketGaps = marketGaps,
                policyStatus = policyValue?.status,
                commentaryAllowed = commentaryAllowed,
            ),
            instrumentUids = instrumentRefs.entries.associate { (uid, ref) -> ref to uid },
            policy = policyValue,
            analyses = accountRows.mapNotNull { accountRow ->
                accountRow.row.analysis?.let { accountRow.ref to it }
            }.toMap(),
        )
        val calendar = corporateCalendar ?: return input
        val corporate = try {
            CorporateFacts(instrumentRefs).build(calendar.read(storedAccounts, now, actions), input)
        } catch (e: RuntimeException) {
            log.warn("Digest share calendar read failed: {}", e.javaClass.simpleName)
            CorporateFacts.unavailable(input)
        }
        return input.copy(sheet = input.sheet.copy(corporate = corporate))
    }

    private fun accountIssues(row: AccountRow, today: LocalDate, policyValue: InvestmentPolicy?): Set<InputIssue> {
        val sync = row.sync
        if (row.stored.account.brokerType == BrokerAccountType.DFA) return emptySet()
        if (row.future) return setOf(InputIssue.FUTURE_PORTFOLIO)
        if (sync == null) return setOf(InputIssue.MISSING_PORTFOLIO)
        val snapshot = sync.snapshot
        val issues = mutableSetOf<InputIssue>()
        if (snapshot.tradingDate < today) issues += InputIssue.STALE_PORTFOLIO
        if (!snapshot.totalValueObserved) issues += InputIssue.MISSING_TOTAL
        if (!snapshot.cashObserved) issues += InputIssue.MISSING_CASH
        val positionsByUid = snapshot.positions.associateBy { it.instrumentUid }
        val unresolved = sync.consistency.problems.filterIsInstance<UnresolvedInstrument>().any { problem ->
            positionsByUid[problem.uid]?.let(::material) == true
        }
        if (unresolved) issues += InputIssue.UNRESOLVED_HOLDING
        if (unresolved || (snapshot.totalValueObserved && snapshot.cashObserved &&
                sync.consistency.problems.any { it is TotalMismatch })
        ) issues += InputIssue.CONSISTENCY
        if (snapshot.positions.any { material(it) && it.currentPrice == null }) issues += InputIssue.MISSING_HOLDING_PRICE
        val policyView = row.analysis?.policy
        if (policyView != null &&
            (!snapshot.totalValueObserved || !policyView.cashValued || policyView.unvalued.isNotEmpty() || policyValue == null)
        ) {
            issues += InputIssue.PARTIAL_POLICY
        }
        return issues
    }

    /** Omit deviations based on partial inputs only in the digest, not in /portfolio or /check. */
    private fun AccountAnalysis.forDigest(): AccountAnalysis {
        val view = policy ?: return this
        val snapshot = sync.snapshot
        val immaterial = snapshot.positions.filterNot(::material).mapTo(mutableSetOf()) { it.instrumentUid }
        val unvalued = view.unvalued.filterNot { it in immaterial }
        val cashValued = snapshot.cashObserved && view.cashValued
        val completeValuation = cashValued && unvalued.isEmpty() &&
            snapshot.positions.none { material(it) && it.currentPrice == null }
        return copy(policy = view.copy(
            cashValued = cashValued,
            unvalued = unvalued,
            deviations = view.deviations.filter { deviation ->
                when (deviation) {
                    is AllocationBreach, is CashBelowMinimum, is CorporateIssuerBreach,
                    is FloaterShareBreach, is LimitBreach -> completeValuation
                    is DrawdownAlert -> snapshot.totalValueObserved
                    is ForbiddenFeatureHeld, is IlliquidHeld, is QualifiedOnlyHeld,
                    is RatingBelowMinimum, is RatingUnknownHeld -> true
                }
            },
        ))
    }

    private fun material(position: Position): Boolean =
        position.quantity.signum() != 0 || !position.marketValue.isZero() || position.accruedInterest?.isZero() == false

    private fun addMarketCandidates(snapshot: MarketSnapshot, now: Instant, candidates: MutableList<Candidate>): List<MarketGap> {
        val today = now.moscowDate()
        val gaps = mutableListOf<MarketGap>()
        val mandatoryIndices = listOf("IMOEX", "RGBI", "RGBITR", "MCFTR")
        mandatoryIndices.forEach { secid ->
            val expected = MarketDataSync.INDICES.single { it.secid == secid }
            val quote = snapshot.indices.singleOrNull { it.series == expected }
            val stats = quote?.stats
            when {
                stats == null -> gaps += MarketGap(FactMetric.INDEX_CLOSE, secid, InputIssue.NO_MARKET_OBSERVATION)
                stats.lastDate > today -> gaps += MarketGap(FactMetric.INDEX_CLOSE, secid, InputIssue.FUTURE_MARKET_OBSERVATION)
                stats.lastClose.signum() <= 0 -> gaps += MarketGap(FactMetric.INDEX_CLOSE, secid, InputIssue.NO_MARKET_OBSERVATION)
                else -> candidates += Candidate(
                    FactMetric.INDEX_CLOSE,
                    FactValue.Decimal(stats.lastClose, FactUnit.POINTS),
                    FactSource.MOEX_ISS,
                    stats.lastDate,
                    dimension = secid,
                    priceBasis = PriceBasis.MAIN_SESSION_CLOSE,
                )
            }
        }
        val keyRate = snapshot.keyRate
        when {
            keyRate?.asOf == null -> gaps += MarketGap(FactMetric.KEY_RATE, null, InputIssue.NO_MARKET_OBSERVATION)
            keyRate.asOf > today -> gaps += MarketGap(FactMetric.KEY_RATE, null, InputIssue.FUTURE_MARKET_OBSERVATION)
            keyRate.percent.signum() <= 0 -> gaps += MarketGap(FactMetric.KEY_RATE, null, InputIssue.NO_MARKET_OBSERVATION)
            else -> candidates += Candidate(
                FactMetric.KEY_RATE, FactValue.Decimal(keyRate.percent, FactUnit.PERCENT), FactSource.CBR,
                keyRate.asOf, dimension = null,
            )
        }
        listOf(CurrencyCode.USD, CurrencyCode.CNY, CurrencyCode("EUR")).forEach { currency ->
            val quote = snapshot.fx.firstOrNull { it.rate.currency == currency }
            when {
                quote == null -> gaps += MarketGap(FactMetric.FX, currency.code, InputIssue.NO_MARKET_OBSERVATION)
                quote.rate.date > today -> gaps += MarketGap(FactMetric.FX, currency.code, InputIssue.FUTURE_MARKET_OBSERVATION)
                quote.rate.rubPerUnit.signum() <= 0 -> gaps += MarketGap(FactMetric.FX, currency.code, InputIssue.NO_MARKET_OBSERVATION)
                else -> candidates += Candidate(
                    FactMetric.FX,
                    FactValue.Decimal(quote.rate.rubPerUnit, FactUnit.RUB_PER_UNIT, quote.rate.currency),
                    FactSource.CBR,
                    quote.rate.date,
                    dimension = currency.code,
                )
            }
        }
        val expectedTenors = listOf("1", "3", "5", "10")
        val curveDate = snapshot.curveDate
        expectedTenors.forEach { tenor ->
            val point = snapshot.curve.firstOrNull { it.tenorYears.stripTrailingZeros().toPlainString() == tenor }
            when {
                curveDate == null || point == null -> gaps += MarketGap(FactMetric.CURVE_YIELD, tenor, InputIssue.NO_MARKET_OBSERVATION)
                curveDate > today -> gaps += MarketGap(FactMetric.CURVE_YIELD, tenor, InputIssue.FUTURE_MARKET_OBSERVATION)
                else -> candidates += Candidate(
                    FactMetric.CURVE_YIELD,
                    FactValue.Decimal(point.yieldPercent, FactUnit.PERCENT),
                    FactSource.MOEX_ISS,
                    curveDate,
                    dimension = tenor,
                )
            }
        }
        return gaps
    }

    private fun addEffectiveDateCandidates(candidates: MutableList<Candidate>) {
        val sourceDates = candidates.filter { it.instrumentRef == null }
            .distinctBy { listOf(it.source, it.date, it.accountRef, it.instrumentRef, it.dimension) }
        sourceDates.forEach { source ->
            candidates += Candidate(
                FactMetric.EFFECTIVE_DATE,
                FactValue.Day(source.date),
                source.source,
                source.date,
                source.observedAt,
                source.accountRef,
                source.instrumentRef,
                source.dimension,
                source.priceBasis,
            )
        }
    }

    private data class AccountRow(
        val stored: StoredAccount,
        val sync: AccountSync?,
        val future: Boolean,
        val analysis: AccountAnalysis?,
    )

    private data class AccountBuild(val row: AccountRow, val ref: String, val issues: MutableSet<InputIssue>)

    private data class HoldingBuild(
        val instrumentRef: String?,
        val label: String,
        val value: Money?,
        val accrued: Money?,
    )

    private data class Candidate(
        val metric: FactMetric,
        val value: FactValue,
        val source: FactSource,
        val date: LocalDate,
        val observedAt: Instant? = null,
        val accountRef: String? = null,
        val instrumentRef: String? = null,
        val dimension: String? = null,
        val priceBasis: PriceBasis? = null,
        val fetchedAt: Instant? = null,
    ) {
        fun toFact(id: String) = Fact(
            id = id,
            metric = metric,
            value = value,
            source = source,
            date = date,
            observedAt = observedAt,
            fetchedAt = fetchedAt,
            priceBasis = priceBasis,
            accountRef = accountRef,
            instrumentRef = instrumentRef,
            dimension = dimension,
        )
    }

    private companion object {
        val log = LoggerFactory.getLogger(StoredFactSheet::class.java)
        val CANDIDATE_ORDER = compareBy<Candidate>(
            { it.accountRef?.removePrefix("A")?.toIntOrNull() ?: 0 },
            { it.instrumentRef?.removePrefix("I")?.toIntOrNull() ?: 0 },
            { it.metric.name },
            { it.dimension.orEmpty() },
            { it.source.name },
            { it.date },
            { it.value.toString() },
        )
    }
}
