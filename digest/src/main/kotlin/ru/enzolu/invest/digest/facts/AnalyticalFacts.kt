package ru.enzolu.invest.digest.facts

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.policy.AllocationBreach
import ru.enzolu.invest.analytics.policy.BreachLevel
import ru.enzolu.invest.analytics.policy.CorporateIssuerBreach
import ru.enzolu.invest.analytics.policy.LimitBreach
import ru.enzolu.invest.analytics.policy.LimitKey
import ru.enzolu.invest.analytics.policy.assetClassOf
import ru.enzolu.invest.digest.analysis.AccountAnalysis
import ru.enzolu.invest.digest.analysis.ClosePair
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.PositionView
import ru.enzolu.invest.digest.analysis.SnapshotComparison
import ru.enzolu.invest.digest.analysis.sessionPair
import ru.enzolu.invest.digest.policy.PolicyLoad
import ru.enzolu.invest.domain.digest.Fact
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactMetric.*
import ru.enzolu.invest.domain.digest.FactSource
import ru.enzolu.invest.domain.digest.FactUnit
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.digest.FactValue.Day
import ru.enzolu.invest.domain.digest.FactValue.Decimal
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.policy.AssetClass
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.price.PriceBasis
import ru.enzolu.invest.domain.time.moscowDate

internal fun Money.decimal() = Decimal(amount, FactUnit.MONEY, currency)
private fun Ratio.decimal() = Decimal(value, FactUnit.RATIO)

/** Append only after the stable observation IDs have been assigned. Inputs always precede their result. */
internal class AnalyticalFacts(
    private val facts: MutableList<Fact>,
    private val account: String,
    val analysis: AccountAnalysis,
    private val refs: Map<InstrumentUid, String>,
) {
    val snapshot = analysis.sync.snapshot
    private val observations = facts.filter { it.accountRef == account }.associateBy { it.metric to it.instrumentRef }
    private val quantities = observations.filterKeys { it.first == QUANTITY }.values.associateBy { it.instrumentRef }
    val positions = analysis.positions.filter { it.position.quantity.signum() != 0 && ref(it) in quantities }
        .sortedBy { it.position.instrumentUid.value }

    fun ref(view: PositionView) = refs[view.position.instrumentUid]
    fun quantity(ref: String) = quantities.getValue(ref)

    fun raw(metric: FactMetric, value: FactValue, source: FactSource, date: LocalDate = snapshot.tradingDate,
            ref: String? = null, dimension: String? = null, at: Instant? = null, fetched: Instant? = null,
            basis: PriceBasis? = null): Fact =
        Fact("F${facts.size + 1}", metric, value, source, date, at, fetched, basis, account, ref, dimension).also(facts::add)

    fun calc(metric: FactMetric, value: FactValue, formula: String, inputs: List<Fact>, ref: String? = null,
             dimension: String? = null, date: LocalDate = snapshot.tradingDate, basis: PriceBasis? = null): Fact =
        Fact("F${facts.size + 1}", metric, value, FactSource.CALC, date, accountRef = account, instrumentRef = ref,
            dimension = dimension, priceBasis = basis, formula = formula, inputs = inputs.map { it.id }).also(facts::add)

    fun append(now: Instant) {
        val total = observations[TOTAL to null]
        val cash = observations[CASH to null]
        if (total != null && cash != null && snapshot.totalValue.amount.signum() > 0 &&
            snapshot.cash.currency == snapshot.totalValue.currency) {
            calc(CASH_SHARE, Ratio.of(snapshot.cash, snapshot.totalValue).decimal(), "cash / total", listOf(cash, total))
        }
        analysis.comparison?.let { performance(it, requireNotNull(total)) }
        val expected = MarketCalendar.expectedCloseDate(now)
        for (view in positions) {
            val bond = view.bond ?: continue
            if (bond.metrics !is ru.enzolu.invest.analytics.bond.FixedBondMetrics || bond.yieldMismatch != null) continue
            val bar = view.recentBars.singleOrNull { it.date == expected } ?: continue
            val yield = bar.yieldPercent?.takeIf { it.signum() > 0 && it == bond.moexYieldPercent } ?: continue
            if (bar.unit != QuoteUnit.PERCENT_OF_NOMINAL || bar.secid != view.series?.secid ||
                bar.board != view.series.board) continue
            raw(BOND_YIELD, Decimal(yield, FactUnit.PERCENT), FactSource.MOEX_ISS, expected, ref(view),
                basis = PriceBasis.MAIN_SESSION_CLOSE)
        }
        val moves = positions.mapNotNull { view -> view.sessionPair(expected)?.let { view to it } }
        if (moves.isNotEmpty()) {
            val start = moves.first().second.start.date
            raw(CLOSE_FROM, Day(start), FactSource.MOEX_ISS, start)
            raw(CLOSE_TO, Day(expected), FactSource.MOEX_ISS, expected)
            moves.forEach { (view, pair) ->
                val ref = requireNotNull(ref(view))
                val currency = view.instrument?.currency ?: return@forEach
                val formula = pair.split?.let { "end / (start * ${it.oldUnits} / ${it.newUnits}) - 1" } ?: "end / start - 1"
                calc(CLOSE_CHANGE, pair.change.decimal(), formula, closes(pair, ref, currency), ref,
                    date = expected, basis = PriceBasis.MAIN_SESSION_CLOSE)
            }
        }
        if (cash != null) deviations(cash)
        bondFacts()
    }

    private fun closes(pair: ClosePair, ref: String? = null, currency: CurrencyCode? = null) =
        listOf(pair.start, pair.end).map { bar ->
            val value = when (bar.unit) {
                QuoteUnit.CURRENCY -> Decimal(bar.close, FactUnit.MONEY, requireNotNull(currency))
                QuoteUnit.PERCENT_OF_NOMINAL -> Decimal(bar.close, FactUnit.PERCENT)
                QuoteUnit.POINTS -> Decimal(bar.close, FactUnit.POINTS)
            }
            raw(INPUT_CLOSE, value, FactSource.MOEX_ISS, bar.date, ref, if (ref == null) bar.secid else bar.board,
                basis = PriceBasis.MAIN_SESSION_CLOSE)
        }

    private fun performance(comparison: SnapshotComparison, total: Fact) {
        val latest = comparison.links.last()
        val previous = latest.start
        val intervalQuality = RECOVERED.takeIf { latest.recovered }
        val periodQuality = RECOVERED.takeIf { comparison.recovered }
        raw(COMPARISON_FROM, Day(previous.tradingDate), FactSource.TINVEST, previous.tradingDate,
            at = previous.takenAt, dimension = intervalQuality)
        val totals = comparison.links.map { link ->
            val start = link.start
            raw(INPUT_TOTAL, start.totalValue.decimal(), FactSource.TINVEST, start.tradingDate, at = start.takenAt,
                dimension = RECOVERED.takeUnless { start.totalValueObserved })
        } + total
        val delta = calc(VALUE_CHANGE, latest.change.decimal(), "end - start", totals.takeLast(2), dimension = intervalQuality)
        val inputs = mutableListOf(totals.first())
        comparison.links.forEachIndexed { index, link ->
            val transfers = link.transfers.map { op ->
                raw(INPUT_TRANSFER, op.amount.decimal(), FactSource.TINVEST, op.ts.moscowDate(), at = op.ts)
            }
            inputs += transfers
            inputs += totals[index + 1]
            if (link === latest && link.flow != null) {
                val net = calc(NET_EXTERNAL_FLOW, link.flow.decimal(), "OperationLedger.net(start, end, transfers)",
                    totals.takeLast(2) + transfers, dimension = intervalQuality)
                val profit = calc(FLOW_ADJUSTED_CHANGE, requireNotNull(link.profit).decimal(), "change - net",
                    listOf(delta, net), dimension = intervalQuality)
                link.rate?.let { calc(LOCAL_INTERVAL_RETURN, it.decimal(), "profit / start",
                    listOf(profit, totals[totals.lastIndex - 1]), dimension = intervalQuality) }
            }
        }
        positions.filterNot { latest.traded(it.position.instrumentUid) }.forEach { contribution(it, previous) }
        val twr = comparison.twr ?: return
        raw(TWR_FROM, Day(twr.from), FactSource.TINVEST, twr.from, at = comparison.links.first().start.takenAt,
            dimension = periodQuality)
        calc(TWR, twr.totalReturn.decimal(), "Twr.of.totalReturn", inputs, dimension = periodQuality)
        calc(CURRENT_DRAWDOWN, twr.currentDrawdown.decimal(), "Twr.of.currentDrawdown", inputs, dimension = periodQuality)
        calc(MAX_DRAWDOWN, twr.maxDrawdown.decimal(), "Twr.of.maxDrawdown", inputs, dimension = periodQuality)
        val deposits = calc(LOCAL_DEPOSITS, requireNotNull(comparison.deposits).decimal(), "OperationLedger.deposits",
            inputs, dimension = periodQuality)
        val withdrawals = calc(LOCAL_WITHDRAWALS, requireNotNull(comparison.withdrawals).decimal(), "OperationLedger.withdrawals",
            inputs, dimension = periodQuality)
        calc(LOCAL_PERIOD_PROFIT, requireNotNull(comparison.profit).decimal(), "end - start - deposits - withdrawals",
            listOf(totals.first(), total, deposits, withdrawals), dimension = periodQuality)
        val stock = comparison.mcftr ?: return
        val equity = calc(MCFTR_RETURN, stock.change.decimal(), "end / start - 1", closes(stock),
            dimension = periodQuality ?: "${stock.start.date}/${stock.end.date}")
        val benchmark = comparison.policyReturn ?: return
        val allocation = (analysis.policy?.load as? PolicyLoad.Loaded)?.policy?.strategic?.allocation ?: return
        val targets = allocation.entries.sortedBy { it.key.name }.map { (asset, band) ->
            raw(INPUT_TARGET, band.target.decimal(), FactSource.POLICY, dimension = asset.name)
        }
        val rates = comparison.rates.map { raw(INPUT_RATE, Decimal(it.percent, FactUnit.PERCENT), FactSource.CBR, it.date) }
        calc(POLICY_RETURN, benchmark.decimal(), "PolicyBenchmark.of(MCFTR, RGBITR, KeyRateAccrual)",
            listOf(equity, totals.first(), total) + closes(requireNotNull(comparison.rgbitr)) + rates + targets, dimension = periodQuality)
    }

    fun price(value: Money, ref: String, day: PortfolioSnapshot) = raw(INPUT_PRICE, value.decimal(), FactSource.TINVEST,
        day.tradingDate, ref, at = day.takenAt, basis = PriceBasis.PORTFOLIO_SNAPSHOT)

    private fun contribution(view: PositionView, previous: PortfolioSnapshot) {
        val splits = view.splits ?: return
        if (splits.crosses(previous.takenAt, snapshot.takenAt)) return
        val ref = ref(view) ?: return
        val position = view.position
        val old = previous.positions.singleOrNull { it.instrumentUid == position.instrumentUid } ?: return
        val start = old.currentPrice ?: return
        val end = position.currentPrice ?: return
        if (position.quantity.compareTo(old.quantity) != 0 || start.currency != end.currency ||
            start.currency != snapshot.totalValue.currency || start.amount.signum() <= 0 || end.amount.signum() <= 0) return
        val oldQuantity = raw(INPUT_QUANTITY, Decimal(old.quantity, FactUnit.PIECES), FactSource.TINVEST,
            previous.tradingDate, ref, at = previous.takenAt)
        calc(PRICE_CONTRIBUTION, ((end - start) * position.quantity).decimal(), "(end - start) * unchanged quantity",
            listOf(price(start, ref, previous), price(end, ref, snapshot), oldQuantity, quantity(ref)), ref,
            basis = PriceBasis.PORTFOLIO_SNAPSHOT)
    }

    private fun deviations(cash: Fact) {
        val policy = analysis.policy ?: return
        val breaches = policy.deviations.filterIsInstance<AllocationBreach>().sortedBy { it.assetClass.name }
        val state = policy.state ?: return
        val limits = policy.deviations.filterIsInstance<LimitBreach>().filter {
            it.limit.key == LimitKey.POSITION_SHARE || it.limit.key == LimitKey.ISSUER_SHARE
        }.sortedWith(compareBy({ it.limit.key }, { it.subject }))
        val corporate = policy.deviations.filterIsInstance<CorporateIssuerBreach>().sortedBy { it.issuerGroup }
        if (breaches.isEmpty() && limits.isEmpty() && corporate.isEmpty()) return
        fun converted(value: Fact): Fact {
            val money = value.value as Decimal
            val currency = requireNotNull(money.currency)
            if (currency == CurrencyCode.RUB) return value
            val fx = policy.fx.getValue(currency)
            val rate = raw(INPUT_FX, Decimal(fx.rate, FactUnit.RUB_PER_UNIT, currency), FactSource.CBR, fx.asOf.moscowDate())
            return calc(INPUT_VALUE, fx.convert(Money(money.amount, currency)).decimal(), "FxRate.convert",
                listOf(value, rate), value.instrumentRef)
        }
        val amounts = state.holdings.sortedBy { it.uid.value }.mapNotNull { holding ->
            val ref = refs[holding.uid] ?: return@mapNotNull null
            val view = positions.singleOrNull { ref(it) == ref } ?: return@mapNotNull null
            val position = view.position
            val clean = position.currentPrice ?: return
            if (clean * position.quantity != position.marketValue) return
            val market = calc(INPUT_VALUE, position.marketValue.decimal(), "clean * quantity",
                listOf(price(clean, ref, snapshot), quantity(ref)), ref)
            val values = mutableListOf(converted(market))
            position.accruedInterest?.let {
                values += converted(raw(INPUT_ACCRUED, it.decimal(), FactSource.TINVEST, ref = ref, at = snapshot.takenAt))
            }
            val asset = assetClassOf(holding.type)
            asset to calc(INPUT_CLASS_VALUE, Money(holding.valueRub, CurrencyCode.RUB).decimal(), "PortfolioStates.sum",
                values, ref, asset.name)
        } + (AssetClass.CASH to converted(cash))
        val total = calc(INPUT_POLICY_TOTAL, Money(state.totalRub, CurrencyCode.RUB).decimal(), "PortfolioState.totalRub",
            amounts.map { it.second })
        fun excess(label: String, actual: Ratio, limit: Ratio, members: List<InstrumentUid>) {
            val group = members.mapNotNull(refs::get).toSet()
            val values = amounts.map { it.second }.filter { it.instrumentRef in group }
            if (values.isEmpty()) return
            val threshold = raw(INPUT_LIMIT, limit.decimal(), FactSource.POLICY, dimension = label)
            calc(LIMIT_EXCESS, Decimal((actual - limit).value, FactUnit.PERCENT_POINTS), "PolicyCheck.share - limit",
                listOf(total, threshold) + values, group.singleOrNull(), label)
        }
        for (limit in limits) {
            val threshold = if (limit.level == BreachLevel.HARD) limit.levels.hard else limit.levels.soft
            val members = state.holdings.filter {
                if (limit.limit.key == LimitKey.POSITION_SHARE) it.uid.value == limit.subject
                else it.type != InstrumentType.ETF && !it.profile.governmentBond && it.profile.issuerGroup.value == limit.subject
            }
            excess("${limit.limit.key}_${limit.level}", limit.actual, threshold, members.map { it.uid })
        }
        for (breach in corporate) {
            val members = state.holdings.filter {
                it.type == InstrumentType.BOND && !it.profile.governmentBond && it.profile.issuerGroup.value == breach.issuerGroup
            }
            excess("CORPORATE_ISSUER", breach.actual, breach.maximum, members.map { it.uid })
        }
        breaches.forEach { breach ->
            val asset = breach.assetClass.name
            val target = raw(INPUT_TARGET, breach.band.target.decimal(), FactSource.POLICY, dimension = asset)
            val band = raw(INPUT_BAND, breach.band.band.decimal(), FactSource.POLICY, dimension = asset)
            val upper = breach.actual > breach.band.target
            val edge = Ratio(breach.band.target.value + if (upper) breach.band.band.value else -breach.band.band.value)
            calc(OUTSIDE_BAND, Decimal((breach.actual - edge).value, FactUnit.PERCENT_POINTS), "PolicyCheck.actual - nearest edge",
                listOf(total, target, band) + amounts.filter { it.first == breach.assetClass }.map { it.second }, dimension = asset)
        }
    }
}
