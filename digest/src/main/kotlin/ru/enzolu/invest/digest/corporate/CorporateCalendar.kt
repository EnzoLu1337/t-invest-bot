package ru.enzolu.invest.digest.corporate

import java.time.Instant
import java.time.LocalDate
import org.slf4j.LoggerFactory
import ru.enzolu.invest.analytics.corporate.CreditEvidence
import ru.enzolu.invest.analytics.corporate.DividendIncome
import ru.enzolu.invest.analytics.corporate.DividendMath
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.analytics.corporate.LegacyScenario
import ru.enzolu.invest.analytics.corporate.Ownership
import ru.enzolu.invest.analytics.corporate.Estimate
import ru.enzolu.invest.analytics.corporate.EventHistory
import ru.enzolu.invest.analytics.corporate.Match
import ru.enzolu.invest.analytics.corporate.Revision
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.analytics.portfolio.UpcomingEvents
import ru.enzolu.invest.digest.analysis.InstrumentActionsSource
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.StoredAccount
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.CorporateEventsRepository
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

enum class CalendarPage { CALENDAR, DIVIDENDS, DIVIDEND_DETAILS, DIVIDEND_HISTORY, INCOME }
enum class DateRole { LAST_BUY, RECORD, PAYMENT, REPORT, COUPON, AMORTIZATION, MATURITY, OFFER }

data class ReportPeriod(val year: Int, val number: Int, val type: String)

data class TimelineRow(val date: LocalDate, val role: DateRole, val uid: InstrumentUid,
    val label: String, val amount: Money?, val perShare: Money? = null,
    val estimate: Estimate? = null, val reportPeriod: ReportPeriod? = null, val dividendRecordDate: LocalDate? = null)

data class DividendDetail(val uid: InstrumentUid, val label: String, val row: DividendRow,
    val estimate: Estimate, val match: Match, val history: EventHistory, val credit: CreditEvidence? = null,
    val legacyScenario: LegacyScenario? = null, val hasEarlyCredit: Boolean = false)

data class AccountCalendar(val account: CalendarAccount, val timeline: List<TimelineRow>,
    val dividends: List<DividendDetail>, val booked: List<Operation>, val warnings: List<String>,
    val histories: Map<CorporateKey, EventHistory>,
    val coverage: Map<CorporateKey, CorporateCoverage> = emptyMap(),
    val revisions: List<DividendRevision> = emptyList(),
    val bondWarnings: List<String> = emptyList(),
    val scheduleUnavailable: Boolean = false,
    val diagnostics: Map<CorporateKey, List<CalendarDiagnostic>> = emptyMap(),
)

data class DividendRevision(val uid: InstrumentUid, val label: String, val revision: Revision)

data class CalendarView(val asOf: Instant, val accounts: List<AccountCalendar>)

class CorporateCalendar(
    private val universe: CorporateUniverse,
    private val repository: CorporateEventsRepository,
    private val bondSchedules: BondScheduleRepository,
    private val instrumentActions: InstrumentActionsSource = InstrumentActionsSource { InstrumentActions(emptyList()) },
) {
    fun read(stored: List<StoredAccount>, asOf: Instant, actions: InstrumentActions? = instrumentActions.load()): CalendarView =
        build(stored, asOf, actions, dividendDetails = false)

    fun readDividends(stored: List<StoredAccount>, asOf: Instant): CalendarView =
        build(stored, asOf, instrumentActions.load(), dividendDetails = true)

    private fun build(stored: List<StoredAccount>, asOf: Instant, actions: InstrumentActions?, dividendDetails: Boolean): CalendarView {
        val flags = lazy { scheduleRead("Snapshot flags") { universe.snapshotFlags() } }
        val selection = scheduleRead("Corporate calendar") { universe.select(stored, asOf, repository) }
        val accounts = selection?.accounts?.map { it.account } ?: universe.load(stored, asOf)
        val today = asOf.moscowDate()
        // Additional history is read only for eligible UIDs already observed in these accounts. It cannot widen
        // the collection window, but keeps recent revisions of older, now-unlisted payments visible.
        val shareHistories = selection?.let { readHistories(it, asOf) }
        val heldBonds = accounts.associate { it.ref to it.heldBonds() }
        val secids = heldBonds.values.flatten().mapTo(mutableSetOf()) { it.secid }
        val schedules = if (secids.isEmpty()) emptyMap() else scheduleRead("Bond calendar") {
            bondSchedules.findBySecids(secids).filter { it.secid in secids }.associateBy { it.secid }
        }
        return CalendarView(asOf, accounts.mapIndexed { index, account ->
            val income = account.income(asOf)
            val share = if (shareHistories != null) {
                val replay = lazy {
                    actions?.let { scheduleRead("Dividend holdings") { universe.replayHistory(account, it) } }
                }
                val rows = selection.accounts[index].shareCalendar(shareHistories, asOf, actions, replay)
                if (!dividendDetails || account.snapshotCoverage(asOf) != CalendarSnapshotCoverage.FRESH) rows
                else rows.copy(dividends = rows.dividends.map { detail ->
                    if (detail.estimate.basis != EstimateBasis.INCOMPLETE) return@map detail
                    val full = replay.value ?: return@map detail
                    val latest = full.current?.snapshot ?: return@map detail
                    val boundaries = flags.value ?: return@map detail
                    val ledger = Ownership(detail.uid, latest, full.history, full.known, full.operations, actions, fullLedger = true)
                    detail.copy(legacyScenario = DividendMath.legacyScenario(detail.row, ledger, asOf, boundaries))
                })
            } else {
                ShareCalendar(unavailable = true)
            }
            val bonds = bondCalendar(heldBonds.getValue(account.ref), schedules, asOf, today)
            income.copy(
                timeline = (share.timeline + bonds.timeline).sortedWith(TIMELINE_ORDER),
                dividends = share.dividends,
                warnings = income.warnings + share.warnings,
                histories = share.histories,
                coverage = share.coverage,
                revisions = share.revisions,
                diagnostics = share.diagnostics,
                bondWarnings = bonds.warnings,
                scheduleUnavailable = share.unavailable,
            )
        })
    }

    /** Income uses only the stored account/snapshot/ledger and does not read either schedule repository. */
    fun readIncome(stored: List<StoredAccount>, asOf: Instant): CalendarView =
        CalendarView(asOf, universe.load(stored, asOf).map { it.income(asOf) })

    private fun readHistories(selection: CorporateSelection, asOf: Instant): CorporateHistories {
        val extra = selection.accounts.flatMapTo(mutableSetOf()) { it.historicalDividendKeys() } - selection.windows.keys
        val older = if (extra.isEmpty()) emptyMap() else scheduleRead("Corporate revisions") {
            repository.history(extra, asOf).filterKeys { it in extra }
        }
        val checks = selection.checks + older.orEmpty()
        val loaded = selection.windows.keys + extra.takeIf { older != null }.orEmpty()
        val histories = loaded.associateWith { key -> EventHistory.of(checks[key].orEmpty().filter { it.key == key }, asOf) }
        return CorporateHistories(histories, if (older == null) extra else emptySet())
    }

    private companion object {
        val log = LoggerFactory.getLogger(CorporateCalendar::class.java)

        inline fun <T> scheduleRead(operation: String, read: () -> T): T? = try {
            read()
        } catch (e: RuntimeException) {
            log.warn("{} read failed: {}", operation, e.javaClass.simpleName)
            null
        }
    }
}

internal val TIMELINE_ORDER = compareBy(TimelineRow::date, TimelineRow::role, { it.uid.value })

internal fun CalendarAccount.label(uid: InstrumentUid): String = known[uid]?.let { "${it.ticker} ${it.name}" }
    ?: "Инструмент не определён"

private fun CalendarAccount.income(asOf: Instant): AccountCalendar {
    val booked = current?.snapshot?.let { DividendIncome.booked(it, operations, asOf) }.orEmpty()
    val warnings = when (snapshotCoverage(asOf)) {
        CalendarSnapshotCoverage.MISSING -> listOf("Нет сохранённого снимка счёта на этот момент.")
        CalendarSnapshotCoverage.STALE -> listOf("Снимок счёта устарел.")
        CalendarSnapshotCoverage.PARTIAL -> listOf("Данные снимка счёта неполные.")
        CalendarSnapshotCoverage.FRESH -> emptyList()
    }
    return AccountCalendar(this, emptyList(), emptyList(), booked, warnings, emptyMap())
}

private data class HeldBond(val position: Position, val instrument: Instrument, val secid: String)
private data class BondCalendar(val timeline: List<TimelineRow> = emptyList(), val warnings: List<String> = emptyList())

private fun CalendarAccount.heldBonds(): List<HeldBond> = current?.snapshot?.positions.orEmpty().mapNotNull { position ->
    val instrument = known[position.instrumentUid]?.takeIf { it.type == InstrumentType.BOND } ?: return@mapNotNull null
    val series = MarketDataSync.seriesOf(instrument) ?: return@mapNotNull null
    HeldBond(position, instrument, series.secid)
}

private fun bondCalendar(
    held: List<HeldBond>, schedules: Map<String, BondSchedule>?, asOf: Instant, today: LocalDate,
): BondCalendar {
    if (held.isEmpty()) return BondCalendar()
    if (schedules == null) return BondCalendar(warnings = listOf("Расписание облигаций недоступно."))
    val freshAfter = asOf.minus(MarketDataSync.REFERENCE_MAX_AGE)
    val fresh = mutableMapOf<InstrumentUid, BondSchedule>()
    val unavailable = held.count { bond ->
        val schedule = schedules[bond.secid]?.takeIf { it.fetchedAt > freshAfter && it.fetchedAt <= asOf }
        if (schedule != null) fresh[bond.instrument.uid] = schedule
        schedule == null
    }
    val labels = held.associate { it.instrument.uid to "${it.instrument.ticker} ${it.instrument.name}" }
    val rows = UpcomingEvents.of(held.map { it.position }, fresh, today.minusDays(1), 31).map {
        TimelineRow(it.date, DateRole.valueOf(it.kind.name), it.instrumentUid, labels.getValue(it.instrumentUid), it.amount)
    }
    val warnings = if (unavailable == 0) emptyList() else listOf("Для облигаций без свежего расписания события не показаны: $unavailable.")
    return BondCalendar(rows, warnings)
}
