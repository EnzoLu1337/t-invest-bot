package ru.enzolu.invest.digest.analysis

import java.time.Instant
import java.time.LocalDate
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.analytics.policy.CorporateIssuerBreach
import ru.enzolu.invest.analytics.policy.DrawdownAlert
import ru.enzolu.invest.analytics.policy.ForbiddenFeatureHeld
import ru.enzolu.invest.analytics.policy.IlliquidHeld
import ru.enzolu.invest.analytics.policy.LimitBreach
import ru.enzolu.invest.analytics.policy.QualifiedOnlyHeld
import ru.enzolu.invest.analytics.policy.RatingBelowMinimum
import ru.enzolu.invest.analytics.policy.RatingUnknownHeld
import ru.enzolu.invest.digest.collect.AccountSync
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketStore
import ru.enzolu.invest.domain.port.DividendIssuer
import ru.enzolu.invest.domain.port.ReportIssuer
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.port.Watched
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.ReportRow
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.supportsShareCalendar
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.time.moscowDate

internal enum class Topic(val weight: Int) {
    POLICY_BREACH(11), DRAWDOWN(10), WITHDRAWAL(10), DOWNGRADE(9), KEY_RATE(8), MOVE(7), UPGRADE(6),
    DIVIDEND(5), REPORT(5), FUNDAMENTALS(5), OFFER(5), MATURITY(5), AMORTIZATION(5), USD(4), CNY(4),
    IMOEX(4), RGBI(4), EUR(4), COMMODITY(4), ROTATION(1)
}

internal data class ScheduledReport(
    val year: Int,
    val number: Int,
    val period: String,
    val issuer: ReportIssuer?,
) : EventEvidence {
    val endMonth: Int? get() = when (period) {
        "PERIOD_TYPE_QUARTER" -> number.takeIf { it in 1..4 }?.times(3)
        "PERIOD_TYPE_SEMIANNUAL" -> number.takeIf { it in 1..2 }?.times(6)
        "PERIOD_TYPE_ANNUAL" -> 12
        else -> null
    }
}

internal data class DividendChange(
    val record: LocalDate,
    val cancelled: Boolean,
    val issuer: DividendIssuer?,
    val perShare: Money?,
) : EventEvidence

internal data class ResearchEvent(
    val uid: InstrumentUid?, val ticker: String, val date: LocalDate, val topic: Topic,
    val evidence: EventEvidence? = null, val watched: Boolean = false,
) {
    val score get() = topic.weight * if (watched) 1 else 2
}
internal data class EventScan(
    val events: List<ResearchEvent>, val incomplete: Boolean, val missing: Set<Topic> = emptySet(),
)

enum class PolicySignalKind { POLICY_BREACH, DRAWDOWN }

data class PolicyResearchSignal(
    val uid: InstrumentUid?,
    val ticker: String,
    val date: LocalDate,
    val kind: PolicySignalKind,
)

/** Convert already calculated local policy deviations into ranking-only research signals. */
fun AccountAnalysis.policyResearchSignals(): List<PolicyResearchSignal> {
    val policy = policy ?: return emptyList()
    val date = analyzedAt.moscowDate()
    val tickers = positions.associate { it.position.instrumentUid to (it.instrument?.ticker ?: it.position.instrumentUid.value) }
    fun uidOf(deviation: ru.enzolu.invest.analytics.policy.PolicyDeviation): InstrumentUid? = when (deviation) {
        is ForbiddenFeatureHeld -> deviation.uid
        is IlliquidHeld -> deviation.uid
        is QualifiedOnlyHeld -> deviation.uid
        is RatingBelowMinimum -> deviation.uid
        is RatingUnknownHeld -> deviation.uid
        is LimitBreach -> deviation.subject.takeIf { subject -> tickers.keys.any { it.value == subject } }?.let(::InstrumentUid)
        is CorporateIssuerBreach -> null
        else -> null
    }
    return policy.deviations.mapNotNull { deviation ->
        when (deviation) {
            is DrawdownAlert -> PolicyResearchSignal(null, "Портфель", date, PolicySignalKind.DRAWDOWN)
            else -> {
                val uid = uidOf(deviation)
                PolicyResearchSignal(uid, uid?.let(tickers::get) ?: "Портфель", date, PolicySignalKind.POLICY_BREACH)
            }
        }
    }.distinctBy { "${it.kind}:${it.uid?.value ?: it.ticker}:$date" }
}

internal fun PolicyResearchSignal.toResearchEvent() = ResearchEvent(
    uid, ticker, date, if (kind == PolicySignalKind.DRAWDOWN) Topic.DRAWDOWN else Topic.POLICY_BREACH,
)

/** Only read saved schedules. The caller supplies the same snapshot used for headline identity. */
class ResearchEvents(
    private val schedules: (Collection<String>) -> List<BondSchedule>,
    private val history: ((Set<CorporateKey>, Instant) -> Map<CorporateKey, List<CorporateCheck>>)? = null,
    private val market: MarketStore? = null,
    private val ratings: IssueRatingHistory? = null,
) {
    internal val sharesEnabled get() = history != null

    internal fun scan(accounts: List<AccountSync>, now: Instant, watched: List<Watched>): EventScan {
        val today = now.moscowDate()
        val held = accounts.flatMap { sync ->
            sync.snapshot.positions.filter { it.quantity.signum() > 0 }.mapNotNull { sync.instruments[it.instrumentUid] }
        }.distinctBy { it.uid }
        val events = mutableSetOf<ResearchEvent>()
        var incomplete = false
        val bonds = held.filter { it.type == InstrumentType.BOND && MarketDataSync.seriesOf(it)?.market == MoexMarket.BONDS }
            .groupBy { it.ticker }
        if (bonds.isNotEmpty()) {
            val rows = try { schedules(bonds.keys).groupBy { it.secid } } catch (_: RuntimeException) { emptyMap() }
            for ((code, issues) in bonds) {
                val bond = issues.singleOrNull()
                val schedule = rows[code]?.singleOrNull()
                if (bond == null || schedule == null || schedule.fetchedAt > now ||
                    schedule.fetchedAt <= now.minus(MarketDataSync.REFERENCE_MAX_AGE)) {
                    incomplete = true
                    continue
                }
                fun add(date: LocalDate, topic: Topic) {
                    if (date in today..today.plusDays(14)) events += bond.event(date, topic)
                }
                schedule.offers.forEach { add(it.date, Topic.OFFER) }
                schedule.amortizations.filter { it.value.signum() > 0 }.forEach {
                    add(it.date, if (it.maturity) Topic.MATURITY else Topic.AMORTIZATION)
                }
            }
        }
        val shares = held.filter { it.supportsShareCalendar() }.associateBy { it.uid }
        if (history != null && shares.isNotEmpty()) {
            val keys = shares.keys.flatMap { uid -> CorporateKind.entries.map { CorporateKey(uid, it) } }.toSet()
            val checks = try { history.invoke(keys, now) } catch (_: RuntimeException) { emptyMap() }
            val from = MarketCalendar.previousTradingDay(today)
            val through = generateSequence(today, MarketCalendar::nextTradingDay).elementAt(3)
            for (key in keys) {
                val series = EventHistory.of(checks[key].orEmpty().filter { it.key == key }, now)
                val share = shares.getValue(key.uid)
                val issuer = DividendIssuer.entries.singleOrNull {
                    share.shareType == ShareType.COMMON && share.ticker == it.ticker && share.isin == it.isin
                }
                if (!series.fresh(today) || series.ambiguous.isNotEmpty()) incomplete = true
                when (key.kind) {
                    CorporateKind.REPORT -> {
                        if (!series.fresh(from) || !series.fresh(through)) incomplete = true
                        val source = ReportIssuer.entries.singleOrNull { it.issuer == issuer }
                        for (row in series.active.filterIsInstance<ReportRow>()) {
                            if (row.day !in from..through) continue
                            val report = ScheduledReport(row.year, row.number, row.period, source)
                            events += ResearchEvent(share.uid, share.ticker, row.day, Topic.REPORT, report)
                        }
                    }
                    CorporateKind.DIVIDEND -> series.changes.groupBy { it.day }.forEach { (day, revisions) ->
                        val last = revisions.last()
                        if (last.kind in setOf(RevisionKind.NEW, RevisionKind.CHANGED, RevisionKind.CANCELLED) &&
                            last.detected.moscowDate() in today.minusDays(2)..today &&
                            series.fresh(day) && day !in series.ambiguous &&
                            (last.kind == RevisionKind.CANCELLED || series.active.any { it.day == day })) {
                            val row = series.active.singleOrNull { it.day == day } as? DividendRow
                            val amount = row?.takeIf { it.type.isBlank() || it.type == "Regular Cash" }?.amount
                                ?.takeIf { it.currency == CurrencyCode.RUB && it.amount.signum() > 0 }
                            val change = DividendChange(day, last.kind == RevisionKind.CANCELLED, issuer, amount)
                            events += ResearchEvent(share.uid, share.ticker, last.detected.moscowDate(), Topic.DIVIDEND, change)
                        }
                    }
                }
            }
        }
        val missing = mutableSetOf<Topic>()
        fun include(scan: EventScan) {
            events += scan.events
            missing += scan.missing
            incomplete = incomplete || scan.incomplete
        }
        market?.let { include(marketEvents(it, now)) }
        ratings?.let { include(ratingEvents(it, accounts, watched, now)) }
        return EventScan(events.sortedWith(compareBy({ it.date }, { it.topic }, { it.ticker })), incomplete, missing)
    }

    private fun Instrument.event(date: LocalDate, topic: Topic) = ResearchEvent(uid, ticker, date, topic)
}
