package ru.enzolu.invest.digest.analysis

import ru.enzolu.invest.analytics.policy.PolicyCheck
import ru.enzolu.invest.analytics.policy.PolicyDeviation
import ru.enzolu.invest.analytics.portfolio.CommissionCalculator
import ru.enzolu.invest.analytics.portfolio.CommissionStats
import ru.enzolu.invest.analytics.profile.ProfileBuilder
import ru.enzolu.invest.analytics.profile.ProfileOverride
import ru.enzolu.invest.digest.policy.OverridesLoad
import ru.enzolu.invest.digest.policy.OverridesSource
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.digest.policy.PolicySource
import ru.enzolu.invest.domain.instrument.InstrumentProfile
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.policy.FactorTag
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.bond.BondMath
import ru.enzolu.invest.analytics.bond.BondMetrics
import ru.enzolu.invest.analytics.bond.FixedBondMetrics
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.analytics.math.BigMath
import ru.enzolu.invest.analytics.portfolio.Allocation
import ru.enzolu.invest.analytics.portfolio.AllocationCalculator
import ru.enzolu.invest.analytics.portfolio.BondEvent
import ru.enzolu.invest.analytics.portfolio.BondExposure
import ru.enzolu.invest.analytics.portfolio.CashFlowSummary
import ru.enzolu.invest.analytics.portfolio.CashOpportunityCost
import ru.enzolu.invest.analytics.portfolio.OperationLedger
import ru.enzolu.invest.analytics.portfolio.RateSensitivity
import ru.enzolu.invest.analytics.portfolio.RateSensitivityCalculator
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.analytics.portfolio.SplitHistory
import ru.enzolu.invest.analytics.portfolio.InstrumentHistory
import ru.enzolu.invest.analytics.portfolio.RealizedReport
import ru.enzolu.invest.analytics.portfolio.UpcomingEvents
import ru.enzolu.invest.analytics.returns.TwrResult
import ru.enzolu.invest.analytics.returns.Xirr
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.heldIssues
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.OperationRepository
import ru.enzolu.invest.domain.port.PortfolioSnapshotRepository
import ru.enzolu.invest.domain.port.SnapshotFlags
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW

/** Bond data of a held bond; [yieldMismatch] = our YTM − MOEX yield when it exceeds 0.5 p.p. */
data class BondView(
    val schedule: BondSchedule?,
    val info: SecurityInfo?,
    val metrics: BondMetrics?,
    val moexYieldPercent: BigDecimal?,
    val yieldMismatch: Pp?,
)

data class PositionView(
    val position: Position,
    val instrument: Instrument?,
    /** MOEX series; null outside MOEX boards. */
    val series: MarketSeries?,
    val stats: InstrumentStats?,
    val freshness: Freshness,
    /** Set for bonds only. */
    val bond: BondView?,
    val recentBars: List<DailyBar> = emptyList(),
    val splits: SplitHistory? = SplitHistory.NONE,
)

/** XIRR since the first operation, TWR over the latest usable snapshot chain, MCFTR over the TWR window. */
data class Returns(
    val xirr: Ratio?,
    val twr: TwrResult?,
    val mcftr: Ratio?,
    val unpricedExternalFlow: Boolean = false,
)

data class PolicyView(
    val load: PolicyLoad,
    val overridesErrors: List<String>,
    val deviations: List<PolicyDeviation>,
    val factorExposure: Map<FactorTag, Ratio>,
    val commission: CommissionStats?,
    val benchmark: Ratio?,
    val unvalued: List<InstrumentUid>,
    val cashValued: Boolean = true,
    val state: ru.enzolu.invest.analytics.policy.PortfolioState? = null,
    val fx: Map<CurrencyCode, ru.enzolu.invest.domain.money.FxRate> = emptyMap(),
)

data class AccountAnalysis(
    val sync: AccountSync,
    val positions: List<PositionView>,
    val allocation: Allocation?,
    /** Date of the CBR rates used for conversion; null without rates. */
    val fxDate: LocalDate?,
    val incomeTotal: CashFlowSummary,
    val incomeYear: CashFlowSummary,
    val realized: RealizedReport,
    val returns: Returns,
    val events: List<BondEvent>,
    val rateSensitivity: RateSensitivity,
    val cashCost: CashOpportunityCost?,
    val profiles: Map<InstrumentUid, InstrumentProfile> = emptyMap(),
    val policy: PolicyView? = null,
    val registryRatings: Map<InstrumentUid, RatingCheck> = emptyMap(),
    val analyzedAt: Instant = sync.snapshot.takenAt,
    val comparison: SnapshotComparison? = null,
    internal val tradeActions: InstrumentActions? = null,
    internal val tradeOperations: List<ru.enzolu.invest.domain.operation.Operation> = emptyList(),
)

/** Spec §7.2–§7.4 metrics of one account from its snapshot, stored operations, snapshots and market data. */
class PortfolioAnalysis(
    private val store: MarketStore,
    private val operations: OperationRepository,
    private val snapshots: PortfolioSnapshotRepository,
    private val instruments: InstrumentRepository,
    private val clock: Clock,
    private val policySource: PolicySource,
    private val overridesSource: OverridesSource,
    private val ratingHistory: IssueRatingRepository? = null,
    internal val instrumentActions: InstrumentActionsSource = InstrumentActionsSource { InstrumentActions(emptyList()) },
) {

    fun priceMoves(syncs: List<AccountSync>, now: Instant): PriceScan =
        scanPrices(syncs, now, store.bars, instrumentActions.load())

    internal fun candidateRating(instrument: Instrument, now: Instant): RatingCheck? {
        val isin = instrument.isin?.takeIf { instrument.type == InstrumentType.BOND } ?: return null
        return ratingHistory?.latest(setOf(isin), now)?.get(isin)
    }

    fun analyze(sync: AccountSync): AccountAnalysis = analyze(sync, policySource.load(), overridesSource.load())

    internal fun analyzeForDigest(
        sync: AccountSync, policy: PolicyLoad, overrides: OverridesLoad, now: Instant,
        actions: InstrumentActions? = instrumentActions.load(),
    ) = analyze(sync, policy, overrides, now, digest = true, actions = actions)

    internal fun analyze(
        sync: AccountSync,
        policyLoad: PolicyLoad,
        overridesLoad: OverridesLoad,
        now: Instant = clock.instant(),
        digest: Boolean = false,
        actions: InstrumentActions? = instrumentActions.load(),
    ): AccountAnalysis {
        val snapshot = sync.snapshot
        val date = snapshot.tradingDate
        val base = snapshot.totalValue.currency
        val rub = base == CurrencyCode.RUB

        // CBR rates are RUB per unit: they convert only into a RUB snapshot.
        val fxRows = if (rub) store.fxRates.findRange(date.minusDays(FX_LOOKBACK_DAYS), date) else emptyList()
        val fx = fxRows.groupBy { it.currency }.mapValues { (_, rates) -> rates.maxBy { it.date }.toFxRate() }

        val series = snapshot.positions.associate { position ->
            position.instrumentUid to sync.instruments[position.instrumentUid]?.let(MarketDataSync::seriesOf)
        }
        val secids = series.values.filterNotNull().map { it.secid }
        val infos = store.securityInfo.findBySecids(secids).associateBy { it.secid }
        val schedules = store.bondSchedules.findBySecids(secids).filter {
            !digest || (it.fetchedAt <= now && it.fetchedAt > now.minus(MarketDataSync.REFERENCE_MAX_AGE))
        }.associateBy { it.secid }

        val views = snapshot.positions.map { position ->
            val instrument = sync.instruments[position.instrumentUid]
            val positionSeries = series[position.instrumentUid]
            val splits = when (instrument?.type) {
                // A stored intraday portfolio can precede both the split and the close being compared.
                InstrumentType.SHARE, InstrumentType.ETF -> actions?.splits(position.instrumentUid, now)
                else -> SplitHistory.NONE
            }
            positionView(position, instrument, positionSeries, positionSeries?.let { infos[it.secid] },
                positionSeries?.let { schedules[it.secid] }, date, now, splits)
        }
        val issuers = views.mapNotNull { view ->
            view.series?.let { infos[it.secid]?.emitterId }?.let { view.position.instrumentUid to it }
        }.toMap()

        val bonds = views.filter { it.instrument?.type == InstrumentType.BOND }
        val bondSchedules = bonds.mapNotNull { view -> view.bond?.schedule?.let { view.position.instrumentUid to it } }.toMap()
        // One exposure per bond: snapshot positions are one per instrument, and the calculator keeps one per uid.
        val exposures = bonds.map(::exposure)
        val keyRate = store.keyRates.findRange(date.minusDays(KEY_RATE_LOOKBACK_DAYS), date).maxByOrNull { it.date }

        val ops = operations.findSince(snapshot.accountId, Instant.EPOCH)
        val yearStart = date.withDayOfYear(1).atStartOfDay(MOSCOW).toInstant()
        val traded = instruments.findByUids(ops.mapNotNull { it.instrumentUid }.toSet() + actions?.uids.orEmpty())
        val catalogue = traded.associateBy { it.uid } + sync.instruments

        val history = snapshots.findRange(snapshot.accountId, LocalDate.EPOCH, date)
            .filter { it.tradingDate < date }.sortedBy { it.tradingDate }
        val loadedPolicy = (policyLoad as? PolicyLoad.Loaded)?.policy
        val flags = if (history.any { !it.totalValueObserved || !it.operationsSynced }) snapshots.snapshotFlags()
            else SnapshotFlags()
        val comparison = SnapshotComparison.of(snapshot, history, ops, store, loadedPolicy, flags)
        val reflected = ops.filter { it.accountId == snapshot.accountId && it.ts <= snapshot.takenAt }
        val unpriced = !digest && OperationLedger.hasUnpricedExternalFlow(reflected, base)
        val xirr = if (digest || unpriced || !snapshot.totalValueObserved || !snapshot.operationsSynced) null
            else Xirr.of(OperationLedger.xirrFlows(reflected, snapshot.totalValue, date))
        val accountReturns = Returns(xirr, comparison?.twr, comparison?.mcftr?.change, unpriced)
        val heldUids = snapshot.positions.map { it.instrumentUid }.toSet()
        val profileInstruments = sync.instruments.filterKeys { it in heldUids }
        val overrides = (overridesLoad as? OverridesLoad.Loaded)?.overrides.orEmpty()
        val issues = sync.heldIssues()
        val checks = ratingHistory?.latest(issues.values.toSet(), now).orEmpty()
        val profiles = profileInstruments.mapValues { (_, instrument) ->
            val override = (instrument.ticker.uppercase().let(overrides::get)
                ?: instrument.isin?.uppercase()?.let(overrides::get))?.let {
                ProfileOverride(it.issuerGroup, it.tags, it.rating, it.bondFeatures)
            }
            val seriesInfo = MarketDataSync.seriesOf(instrument)?.let { infos[it.secid] }
            val stats = views.firstOrNull { it.position.instrumentUid == instrument.uid }?.stats
            ProfileBuilder.build(instrument, seriesInfo, stats, override, now, issues[instrument.uid]?.let(checks::get))
        }
        val policyView = if (!PortfolioStates.isEligible(sync)) null else {
            val fxByCurrency = fx
            val (policyState, unvalued) = PortfolioStates.of(sync, profiles) { currency -> fxByCurrency[currency] }
            val currentDrawdown = accountReturns.twr?.currentDrawdown
            PolicyView(
                state = policyState,
                fx = fx,
                load = policyLoad,
                overridesErrors = (overridesLoad as? OverridesLoad.Invalid)?.errors.orEmpty(),
                deviations = loadedPolicy?.let { PolicyCheck.check(it, policyState, currentDrawdown) }.orEmpty(),
                factorExposure = PolicyCheck.factorExposure(policyState),
                commission = CommissionCalculator.of(ops, traded.associateBy { it.uid }, now),
                benchmark = comparison?.policyReturn,
                unvalued = unvalued,
                cashValued = snapshot.cash.currency == CurrencyCode.RUB || snapshot.cash.currency in fxByCurrency,
            )
        }

        return AccountAnalysis(
            tradeActions = actions.takeIf { digest },
            tradeOperations = if (digest) ops.filter { it.ts <= snapshot.takenAt } else emptyList(),
            comparison = comparison,
            analyzedAt = now,
            registryRatings = issues.mapNotNull { (uid, isin) -> checks[isin]?.let { uid to it } }.toMap(),
            profiles = profiles,
            policy = policyView,
            sync = sync,
            positions = views,
            allocation = AllocationCalculator.of(snapshot, sync.instruments, issuers, fx),
            fxDate = fxRows.maxOfOrNull { it.date },
            incomeTotal = OperationLedger.summarize(ops, base),
            incomeYear = OperationLedger.summarize(ops, base, yearStart),
            realized = InstrumentHistory.reconcile(
                snapshot, ops, catalogue.mapValues { it.value.type }, actions,
                catalogue.mapNotNull { (uid, item) -> item.isin?.let { uid to it } }.toMap(),
            ),
            returns = accountReturns,
            events = UpcomingEvents.of(bonds.map { it.position }, bondSchedules, date),
            rateSensitivity = RateSensitivityCalculator.of(exposures, base),
            // CashOpportunityCost does not check the currency: the key rate applies to RUB cash only.
            cashCost = keyRate?.takeIf { rub }?.let { CashOpportunityCost.of(snapshot.cash, it) },
        )
    }

    private fun positionView(
        position: Position,
        instrument: Instrument?,
        series: MarketSeries?,
        info: SecurityInfo?,
        schedule: BondSchedule?,
        date: LocalDate,
        now: Instant,
        splits: SplitHistory?,
    ): PositionView {
        val bars = series?.let { store.bars.findRange(it.secid, it.board, date.minusDays(HISTORY_DAYS), date) }.orEmpty()
        val stats = InstrumentStats.of(bars, splits)
        val bondInstrument = instrument?.takeIf { it.type == InstrumentType.BOND }
        val freshness = if (series == null) {
            Freshness.NO_DATA
        } else {
            MarketCalendar.freshness(stats?.lastDate, now, bond = bondInstrument != null)
        }
        val lastBar = bars.maxByOrNull { it.date }
        val bond = bondInstrument?.let { bondView(position, it, schedule, info, lastBar, date) }
        return PositionView(position, instrument, series, stats, freshness, bond, bars.sortedBy { it.date }.takeLast(2), splits)
    }

    private fun bondView(
        position: Position,
        instrument: Instrument,
        schedule: BondSchedule?,
        info: SecurityInfo?,
        lastBar: DailyBar?,
        date: LocalDate,
    ): BondView {
        // T-API accrued interest refers to the T+1 settlement date; a coupon paid on that date goes to the seller.
        val metrics = schedule?.let { bondSchedule ->
            if (bondSchedule.faceUnit != CurrencyCode.RUB || instrument.currency != CurrencyCode.RUB) return@let null
            val settle = MarketCalendar.rubBondSettlement(date) ?: return@let null
            dirtyPrice(position, bondSchedule.faceUnit)
                ?.let { BondMath.metrics(bondSchedule, BondFlag.FLOATING in instrument.flags, settle, it) }
        }
        val moexYield = lastBar?.yieldPercent?.takeIf { it.signum() > 0 }
        val mismatch = (metrics as? FixedBondMetrics)
            ?.let { fixed -> moexYield?.let { fixed.ytm - Ratio.ofPercent(it.toPlainString()) } }
            ?.takeIf { it.value.abs() > YIELD_TOLERANCE_PP }
        return BondView(schedule, info, metrics, moexYield, mismatch)
    }

    /**
     * T-API price plus accrued interest per bond, in [faceUnit]. Null when the price or the accrued interest is in
     * another currency, or when the price, the quantity or the result is not positive.
     */
    private fun dirtyPrice(position: Position, faceUnit: CurrencyCode): BigDecimal? {
        val price = position.currentPrice ?: return null
        val accrued = position.accruedInterest
        if (price.currency != faceUnit || (accrued != null && accrued.currency != faceUnit)) return null
        if (price.amount.signum() <= 0 || position.quantity.signum() <= 0) return null
        val accruedPerBond = accrued?.amount?.divide(position.quantity, BigMath.MC) ?: BigDecimal.ZERO
        return (price.amount + accruedPerBond).takeIf { it.signum() > 0 }
    }

    /**
     * Rate exposure of a held bond at its dirty value. A position without a dirty value (accrued interest in another
     * currency) gets no metrics, so rate sensitivity lists it as missing; its market value only fills the field.
     */
    private fun exposure(view: PositionView): BondExposure {
        val uid = view.position.instrumentUid
        val dirty = dirtyValue(view.position) ?: return BondExposure(uid, view.position.marketValue, null)
        return BondExposure(uid, dirty, view.bond?.metrics)
    }

    /** Market value plus accrued interest; null when they are in different currencies. */
    private fun dirtyValue(position: Position): Money? {
        val accrued = position.accruedInterest ?: return position.marketValue
        return if (accrued.currency == position.marketValue.currency) position.marketValue + accrued else null
    }

    internal companion object {
        const val HISTORY_DAYS = 400L
        const val FX_LOOKBACK_DAYS = 10L
        private const val KEY_RATE_LOOKBACK_DAYS = 30L
        val YIELD_TOLERANCE_PP = BigDecimal("0.5")
    }
}
