package ru.enzolu.invest.config

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import ru.enzolu.invest.analytics.corporate.RevisionKind
import ru.enzolu.invest.digest.corporate.AccountCalendar
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.corporate.DividendRevision
import ru.enzolu.invest.digest.corporate.DividendDetail
import ru.enzolu.invest.digest.corporate.TimelineRow
import ru.enzolu.invest.digest.collect.PortfolioSync
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.time.moscowDate

fun interface WebCorporateCalendarSource {
    fun read(page: CalendarPage, from: LocalDate?, through: LocalDate?): WebCalendarResponse
}

data class WebCalendarResponse(
    val state: String,
    val asOf: String?,
    val accounts: List<WebCalendarAccount> = emptyList(),
    val warnings: List<String> = emptyList(),
)

data class WebCalendarAccount(
    val ref: String,
    val name: String,
    val snapshotAt: String?,
    val timeline: List<WebCalendarTimelineRow> = emptyList(),
    val dividends: List<WebCalendarDividend> = emptyList(),
    val booked: List<WebCalendarOperation> = emptyList(),
    val coverage: List<WebCalendarCoverage> = emptyList(),
    val revisions: List<WebCalendarRevision> = emptyList(),
    val warnings: List<String> = emptyList(),
)

data class WebCalendarCoverage(val key: String, val state: String)

data class WebCalendarRevision(
    val date: String,
    val kind: String,
    val detectedAt: String,
    val previousDate: String? = null,
    val currentDate: String? = null,
    val label: String = "Инструмент не определён",
    val assetClass: String? = null,
    val previousAmount: WebMoney? = null,
    val currentAmount: WebMoney? = null,
    val previousPaymentDate: String? = null,
    val currentPaymentDate: String? = null,
    val previousLastBuy: String? = null,
    val currentLastBuy: String? = null,
)

data class WebCalendarTimelineRow(
    val date: String,
    val role: String,
    val label: String,
    val amount: WebMoney?,
    val assetClass: String? = null,
    val perShare: WebMoney? = null,
    val estimate: WebMoney? = null,
    val reportPeriod: String? = null,
)

data class WebCalendarDividend(
    val date: String,
    val label: String,
    val amount: WebMoney?,
    val assetClass: String? = null,
    val recordDate: String? = null,
    val lastBuy: String? = null,
    val paymentDate: String? = null,
    val estimate: WebMoney? = null,
    val estimateBasis: String,
    val match: String,
    val credit: WebMoney? = null,
    val creditDate: String? = null,
    val earlyCredit: Boolean = false,
    val availability: String? = null,
)

data class WebCalendarOperation(
    val date: String,
    val type: String,
    val label: String,
    val amount: WebMoney,
    val assetClass: String? = null,
)

internal fun WebCalendarResponse.filtered(
    account: String? = null,
    instrument: String? = null,
    assetClass: String? = null,
    status: String? = null,
): WebCalendarResponse {
    fun matches(value: String?, expected: String?) = expected.isNullOrBlank() || expected == "all" ||
        value.equals(expected, ignoreCase = true)
    fun instrumentMatches(label: String) = instrument.isNullOrBlank() || label.contains(instrument, ignoreCase = true)
    val selected = when {
        account.isNullOrBlank() || account == "all" -> accounts
        accounts.any { it.ref == account } -> accounts.filter { it.ref == account }
        else -> listOfNotNull(accounts.singleOrNull { it.name == account })
    }
    val filteredAccounts = selected.map { item ->
        item.copy(
            timeline = item.timeline.filter { row ->
                instrumentMatches(row.label) && matches(row.assetClass, assetClass) && matches(row.role, status)
            },
            dividends = item.dividends.filter { row ->
                instrumentMatches(row.label) && matches(row.assetClass, assetClass) &&
                    (matches(row.match, status) || matches(row.estimateBasis, status))
            },
            booked = item.booked.filter { row ->
                instrumentMatches(row.label) && matches(row.assetClass, assetClass) && matches(row.type, status)
            },
            revisions = item.revisions.filter { row ->
                instrumentMatches(row.label) && matches(row.assetClass, assetClass) && matches(row.kind, status)
            },
            coverage = item.coverage.filter { instrumentMatches(it.key) },
        )
    }
    val accountWarnings = accounts.flatMap { it.warnings }.toSet()
    val visible = warnings.filterNot { it in accountWarnings } + selected.flatMap { it.warnings }
    return copy(accounts = filteredAccounts, warnings = visible.distinct())
}

internal fun WebCorporateCalendarSource(
    sync: PortfolioSync,
    calendar: CorporateCalendar?,
    clock: java.time.Clock,
): WebCorporateCalendarSource = WebCorporateCalendarSource { page, from, through ->
    val service = calendar ?: return@WebCorporateCalendarSource WebCalendarResponse(
        state = "UNAVAILABLE", asOf = clock.instant().toString(), warnings = listOf("Календарь недоступен: источник не включён."),
    )
    val view = when (page) {
        CalendarPage.CALENDAR -> service.read(sync.storedAccounts(), clock.instant())
        CalendarPage.DIVIDENDS, CalendarPage.DIVIDEND_DETAILS, CalendarPage.DIVIDEND_HISTORY ->
            service.readDividends(sync.storedAccounts(), clock.instant())
        CalendarPage.INCOME -> service.readIncome(sync.storedAccounts(), clock.instant())
    }
    view.toWebCalendar(from, through)
}

internal fun CalendarView.toWebCalendar(from: LocalDate? = null, through: LocalDate? = null): WebCalendarResponse {
    val accounts = accounts.map { it.toWebCalendar(from, through) }
    val warnings = accounts.flatMap { it.warnings }.distinct()
    val hasData = accounts.any {
        it.timeline.isNotEmpty() || it.dividends.isNotEmpty() || it.booked.isNotEmpty() || it.revisions.isNotEmpty()
    }
    val state = when {
        accounts.isEmpty() || !hasData && warnings.isNotEmpty() -> "UNAVAILABLE"
        warnings.isNotEmpty() -> "PARTIAL"
        else -> "FRESH"
    }
    return WebCalendarResponse(state, asOf.toString(), accounts, warnings)
}

private fun AccountCalendar.toWebCalendar(from: LocalDate?, through: LocalDate?): WebCalendarAccount {
    fun inRange(date: LocalDate) = (from == null || date >= from) && (through == null || date <= through)
    val snapshot = account.current?.snapshot?.takenAt?.toString()
    return WebCalendarAccount(
        ref = account.ref,
        name = account.label.ifBlank { account.ref },
        snapshotAt = snapshot,
        timeline = timeline.filter { inRange(it.date) }.map { it.toWeb(account) },
        dividends = dividends.filter { inRange(it.row.day) }.map { it.toWeb(account) },
        booked = booked.filter { inRange(it.ts.moscowDate()) }.map { it.toWeb(account) },
        coverage = coverage.entries.map { (key, state) ->
            val label = account.known[key.uid]?.ticker?.takeIf { it.isNotBlank() } ?: "Инструмент не определён"
            WebCalendarCoverage("$label · ${key.kind.name}", state.name)
        },
        revisions = revisions.filter { inRange(it.revision.day) }
            .sortedByDescending { it.revision.detected }
            .map { it.toWeb(account.known[it.uid]?.type?.name) },
        warnings = (warnings + bondWarnings + if (scheduleUnavailable) listOf("Календарь акций недоступен.") else emptyList()).distinct(),
    )
}

// A provider timestamp that straddles the UTC and Moscow date boundary is ambiguous.
private fun Instant.confirmedDate(): LocalDate? = atOffset(UTC).toLocalDate().takeIf { it == moscowDate() }

private fun DividendRow.paymentDate() = payment?.confirmedDate()?.takeIf { it >= day }?.toString()
private fun DividendRow.lastBuyDate() = lastBuy?.confirmedDate()?.takeIf { it <= day }?.toString()

private fun DividendRevision.toWeb(assetClass: String?): WebCalendarRevision {
    val before = revision.previous as? DividendRow
    val after = (revision.current as? DividendRow)?.takeIf {
        revision.kind == RevisionKind.CHANGED || revision.kind == RevisionKind.NEW
    }
    return WebCalendarRevision(
        date = revision.day.toString(), kind = revision.kind.name, detectedAt = revision.detected.toString(),
        label = label, assetClass = assetClass,
        previousDate = before?.at?.confirmedDate()?.toString(), currentDate = after?.at?.confirmedDate()?.toString(),
        previousAmount = before?.amount.toWeb(), currentAmount = after?.amount.toWeb(),
        previousPaymentDate = before?.paymentDate(), currentPaymentDate = after?.paymentDate(),
        previousLastBuy = before?.lastBuyDate(), currentLastBuy = after?.lastBuyDate(),
    )
}

private fun TimelineRow.toWeb(account: ru.enzolu.invest.digest.corporate.CalendarAccount) = WebCalendarTimelineRow(
    date = date.toString(), role = role.name, label = label, amount = amount.toWeb(), perShare = perShare.toWeb(),
    assetClass = account.known[uid]?.type?.name,
    estimate = estimate?.amount.toWeb(),
    reportPeriod = reportPeriod?.let { "${it.year}-${it.number}-${it.type}" },
)

private fun DividendDetail.toWeb(account: ru.enzolu.invest.digest.corporate.CalendarAccount): WebCalendarDividend {
    // Reference rows include former and cancelled terms. Only active terms carry usable schedule dates.
    val active = history.active.filterIsInstance<DividendRow>().singleOrNull { it.day == row.day }
    val availability = when {
        row.day in history.ambiguous -> "CONFLICT"
        !history.fresh(row.day) -> "STALE"
        row.type == "Cancelled" -> "CANCELLED"
        active == null -> "MISSING"
        else -> null
    }
    val scheduled = active?.takeIf { availability == null }
    return WebCalendarDividend(
        date = row.day.toString(), label = label, amount = row.amount.toWeb(), assetClass = account.known[uid]?.type?.name,
        recordDate = row.at.confirmedDate()?.toString(),
        lastBuy = scheduled?.lastBuyDate(), paymentDate = scheduled?.paymentDate(),
        estimate = estimate.amount.toWeb(), estimateBasis = estimate.basis.name, match = match.name,
        credit = credit?.amount.toWeb(), creditDate = credit?.day?.toString(), earlyCredit = hasEarlyCredit,
        availability = availability,
    )
}

private fun Operation.toWeb(account: ru.enzolu.invest.digest.corporate.CalendarAccount) = WebCalendarOperation(
    date = ts.moscowDate().toString(), type = type.name,
    label = instrumentUid?.let { account.known[it]?.ticker }?.takeIf(String::isNotBlank) ?: "Инструмент не определён",
    amount = amount.toWeb()!!, assetClass = instrumentUid?.let { account.known[it]?.type?.name },
)

private fun Money?.toWeb() = this?.let { WebMoney(it.amount.toPlainString(), it.currency.code) }
