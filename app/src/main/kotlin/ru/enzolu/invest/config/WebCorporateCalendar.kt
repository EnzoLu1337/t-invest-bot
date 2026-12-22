package ru.enzolu.invest.config

import java.time.LocalDate
import ru.enzolu.invest.digest.corporate.AccountCalendar
import ru.enzolu.invest.digest.corporate.CalendarPage
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.CorporateCalendar
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.corporate.DividendDetail
import ru.enzolu.invest.digest.corporate.TimelineRow
import ru.enzolu.invest.digest.collect.PortfolioSync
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
)

data class WebCalendarOperation(
    val date: String,
    val type: String,
    val label: String,
    val amount: WebMoney,
)

internal fun WebCalendarResponse.filtered(
    account: String? = null,
    instrument: String? = null,
    assetClass: String? = null,
    status: String? = null,
): WebCalendarResponse {
    fun matches(value: String?, expected: String?) = expected.isNullOrBlank() || expected == "all" ||
        value.orEmpty().contains(expected, ignoreCase = true)
    val filteredAccounts = accounts.filter { matches(it.ref, account) || matches(it.name, account) }.map { item ->
        item.copy(
            timeline = item.timeline.filter { row -> matches(row.label, instrument) && matches(row.assetClass, assetClass) && matches(row.role, status) },
            dividends = item.dividends.filter { row ->
                matches(row.label, instrument) && matches(row.assetClass, assetClass) &&
                    (status.isNullOrBlank() || status == "all" || matches(row.match, status) || matches(row.estimateBasis, status))
            },
            booked = item.booked.filter { row -> matches(row.label, instrument) && matches(row.type, status) },
        )
    }
    return copy(accounts = filteredAccounts)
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
    val hasData = accounts.any { it.timeline.isNotEmpty() || it.dividends.isNotEmpty() || it.booked.isNotEmpty() }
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
            val label = account.known[key.uid]?.ticker?.takeIf { it.isNotBlank() } ?: key.uid.value
            WebCalendarCoverage("$label · ${key.kind.name}", state.name)
        },
        revisions = revisions.filter { inRange(it.revision.day) }.map { revision ->
            WebCalendarRevision(
                date = revision.revision.day.toString(), kind = revision.revision.kind.name,
                detectedAt = revision.revision.detected.toString(), previousDate = revision.revision.previous?.day?.toString(),
                currentDate = revision.revision.current?.day?.toString(),
            )
        },
        warnings = (warnings + bondWarnings + if (scheduleUnavailable) listOf("Календарь акций недоступен.") else emptyList()).distinct(),
    )
}

private fun TimelineRow.toWeb(account: ru.enzolu.invest.digest.corporate.CalendarAccount) = WebCalendarTimelineRow(
    date = date.toString(), role = role.name, label = label, amount = amount.toWeb(), perShare = perShare.toWeb(),
    assetClass = account.known[uid]?.type?.name,
    estimate = estimate?.amount.toWeb(),
    reportPeriod = reportPeriod?.let { "${it.year}-${it.number}-${it.type}" },
)

private fun DividendDetail.toWeb(account: ru.enzolu.invest.digest.corporate.CalendarAccount) = WebCalendarDividend(
    date = row.day.toString(), label = label, amount = row.amount.toWeb(), assetClass = account.known[uid]?.type?.name,
    recordDate = row.at.moscowDate().toString(),
    lastBuy = row.lastBuy?.moscowDate()?.toString(), paymentDate = row.payment?.moscowDate()?.toString(),
    estimate = estimate.amount.toWeb(), estimateBasis = estimate.basis.name, match = match.name,
    credit = credit?.amount.toWeb(), creditDate = credit?.day?.toString(), earlyCredit = hasEarlyCredit,
)

private fun Operation.toWeb(account: ru.enzolu.invest.digest.corporate.CalendarAccount) = WebCalendarOperation(
    date = ts.moscowDate().toString(), type = type.name, label = instrumentUid?.let { account.known[it]?.ticker ?: it.value }
        ?: "Инструмент не определён", amount = amount.toWeb()!!,
)

private fun Money?.toWeb() = this?.let { WebMoney(it.amount.toPlainString(), it.currency.code) }
