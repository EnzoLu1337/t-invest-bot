package ru.enzolu.invest.digest.facts

import java.time.LocalDate
import java.time.ZoneOffset.UTC
import java.util.Collections
import ru.enzolu.invest.analytics.corporate.DividendMath
import ru.enzolu.invest.digest.analysis.MarketCalendar
import ru.enzolu.invest.digest.analysis.sessionPair
import ru.enzolu.invest.digest.corporate.AccountCalendar
import ru.enzolu.invest.digest.corporate.CalendarDiagnostic
import ru.enzolu.invest.digest.corporate.CalendarView
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.corporate.TIMELINE_ORDER
import ru.enzolu.invest.digest.corporate.TimelineRow
import ru.enzolu.invest.digest.corporate.label
import ru.enzolu.invest.digest.corporate.providerDate
import ru.enzolu.invest.domain.digest.CorporateEvidence
import ru.enzolu.invest.domain.digest.DigestAccount
import ru.enzolu.invest.domain.digest.FactMetric
import ru.enzolu.invest.domain.digest.FactValue
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.time.moscowDate

/** Reuses stable base refs without altering holdings, provider facts or analytical results. */
internal class CorporateFacts(private val instrumentRefs: Map<InstrumentUid, String>) {
    fun build(view: CalendarView, input: DigestInput): List<CorporateEvidence> = buildList {
        val today = input.sheet.date
        val expected = MarketCalendar.expectedCloseDate(view.asOf)
        val accounts = input.sheet.accounts.associateBy(DigestAccount::ref)
        val facts = input.sheet.facts.groupBy { it.accountRef }
        // Keep one local identity per UID even when another account still holds it under an I-ref.
        val historical = view.accounts.flatMap { it.histories.keys.map(CorporateKey::uid) }.distinct()
            .sortedBy(InstrumentUid::value).mapIndexed { index, uid -> uid to "H${index + 1}" }.toMap()
        for (calendar in view.accounts) {
            val account = accounts[calendar.account.ref] ?: continue
            val ref = account.ref
            if (calendar.scheduleUnavailable) {
                add(readFailure(ref, today))
                continue
            }
            val held = calendar.account.current?.snapshot?.positions.orEmpty()
                .filter { it.quantity.signum() > 0 }.mapTo(mutableSetOf()) { it.instrumentUid }
            val holdingRefs = account.holdings.mapNotNull { it.instrumentRef }.toSet()
            fun subject(uid: InstrumentUid) = instrumentRefs[uid]?.takeIf { uid in held && it in holdingRefs }
                ?: historical.getValue(uid)

            val accountFacts = facts[ref].orEmpty()
            val highlighted = accountFacts.highlights()
            val moves = accountFacts.filter {
                it.metric == FactMetric.CLOSE_CHANGE && it.id in highlighted && (it.value as FactValue.Decimal).amount.signum() != 0
            }.associateBy { it.instrumentRef }
            for (position in input.analyses[ref]?.positions.orEmpty()) {
                val instrument = position.instrument?.takeIf { position.position.quantity.signum() > 0 } ?: continue
                val move = moves[instrumentRefs[instrument.uid]] ?: continue
                val pair = position.sessionPair(expected) ?: continue
                // The dividend's per-share basis is not established across a split.
                if (pair.split != null) continue
                val history = calendar.histories[CorporateKey(instrument.uid, CorporateKind.DIVIDEND)] ?: continue
                val ratio = DividendMath.adjusted(instrument, history, pair.start, pair.end) ?: continue
                val row = history.active.filterIsInstance<DividendRow>()
                    .singleOrNull { it.lastBuy?.providerDate() == pair.start.date } ?: continue
                val check = history.latest ?: continue
                add(CorporateEvidence(ref, move.instrumentRef, instrument.ticker, CorporateRole.ADJUSTED_CLOSE,
                    pair.end.date, check.id, check.completedAt,
                    values = buildMap {
                        put(CorporateField.CHECK_STATUS, CorporateCoverage.FRESH.name)
                        dividendTerms(row)
                        put(CorporateField.P0, pair.start.close.toPlainString())
                        put(CorporateField.P1, pair.end.close.toPlainString())
                        put(CorporateField.ADJUSTED_RATIO, ratio.value.toPlainString())
                    }, formula = "(P1 + D - P0) / P0", inputs = Collections.unmodifiableList(listOf(move.id) + move.inputs)))
            }

            val through = today.plusDays(14)
            calendar.timeline.asSequence().filter { it.date > today && it.date <= through && it.role in EQUITY_DATES }
                .sortedWith(TIMELINE_ORDER).mapNotNull { row ->
                    val localRef = if (row.role == DateRole.REPORT) instrumentRefs[row.uid] ?: historical.getValue(row.uid)
                        else subject(row.uid)
                    calendar.timelineEvidence(row, localRef)
                }.forEach(::add)

            for ((key, state) in calendar.coverage) {
                val check = calendar.histories[key]?.latest
                val role = if (key.kind == CorporateKind.DIVIDEND) CorporateRole.DIVIDEND_CHECK else CorporateRole.REPORT_CHECK
                val localRef = subject(key.uid)
                val label = calendar.account.label(key.uid)
                add(CorporateEvidence(ref, localRef, label, role, check?.completedAt?.moscowDate() ?: today,
                    check?.id, check?.completedAt, values = buildMap {
                        put(CorporateField.CHECK_STATUS, state.name)
                        check?.failure?.let { put(CorporateField.WARNING_CODE, it.name) }
                    }))
                for (diagnostic in calendar.diagnostics[key].orEmpty()) {
                    add(CorporateEvidence(ref, localRef, label, CorporateRole.DIAGNOSTIC, diagnostic.day,
                        check?.id, check?.completedAt, values = diagnostic.values(key.kind)))
                }
            }
            for (warning in calendar.warnings) {
                add(CorporateEvidence(ref, null, warning, CorporateRole.WARNING, today, null, null,
                    values = mapOf(CorporateField.WARNING_CODE to "PARTIAL_COVERAGE")))
            }
        }
    }

    private fun CalendarDiagnostic.values(kind: CorporateKind): Map<String, String> = buildMap {
        put(CorporateField.EVENT_KIND, kind.name)
        when (this@values) {
            is CalendarDiagnostic.Conflict -> {
                put(CorporateField.WARNING_CODE, "CONFLICT")
                detectedAt?.let { put(CorporateField.DETECTED_AT, it.toString()) }
            }
            is CalendarDiagnostic.DateMismatch -> {
                put(CorporateField.WARNING_CODE, "DATE_MISMATCH")
                put(CorporateField.DATE_FIELD, field.name)
                put(CorporateField.SOURCE_AT, sourceAt.toString())
                put(CorporateField.UTC_DATE, sourceAt.atOffset(UTC).toLocalDate().toString())
                put(CorporateField.MOSCOW_DATE, sourceAt.moscowDate().toString())
                put(CorporateField.DETECTED_AT, detectedAt.toString())
            }
        }
    }

    private fun AccountCalendar.timelineEvidence(row: TimelineRow, subject: String): CorporateEvidence? {
        val kind = if (row.role == DateRole.REPORT) CorporateKind.REPORT else CorporateKind.DIVIDEND
        val history = histories[CorporateKey(row.uid, kind)] ?: return null
        val check = history.latest ?: return null
        val terms = if (kind == CorporateKind.DIVIDEND) history.active.filterIsInstance<DividendRow>()
            .singleOrNull { it.day == row.dividendRecordDate } ?: return null else null
        return CorporateEvidence(account.ref, subject, row.label, row.role.name, row.date, check.id, check.completedAt,
            values = buildMap {
                put(CorporateField.CHECK_STATUS, CorporateCoverage.FRESH.name)
                terms?.let { dividendTerms(it) }
                row.reportPeriod?.let { put(CorporateField.REPORT_PERIOD, "${it.type}:${it.year}:${it.number}") }
                row.estimate?.let { estimate ->
                    put(CorporateField.BASIS, estimate.basis.name)
                    estimate.pieces?.let { put(CorporateField.QUANTITY, it.toPlainString()) }
                    estimate.observedAt?.let { put(CorporateField.SNAPSHOT_AT, it.toString()) }
                    estimate.anchorAt?.let { put(CorporateField.ANCHOR_AT, it.toString()) }
                    estimate.reconciledAt?.let { put(CorporateField.RECONCILED_AT, it.toString()) }
                    estimate.amount?.let { put(CorporateField.ESTIMATED_AMOUNT, it.amount.toPlainString()) }
                }
            }, formula = "Q * D".takeIf { row.estimate?.amount != null })
    }

    private fun MutableMap<String, String>.dividendTerms(row: DividendRow) {
        put(CorporateField.RECORD, row.day.toString())
        row.lastBuy?.providerDate()?.takeIf { it <= row.day }?.let { put(CorporateField.LAST_BUY, it.toString()) }
        row.payment?.providerDate()?.takeIf { it >= row.day }?.let { put(CorporateField.PAYMENT, it.toString()) }
        row.amount?.let { amount ->
            put(CorporateField.PER_SHARE, amount.amount.toPlainString())
            put(CorporateField.CURRENCY, amount.currency.code)
        }
    }

    companion object {
        private val EQUITY_DATES = setOf(DateRole.LAST_BUY, DateRole.RECORD, DateRole.PAYMENT, DateRole.REPORT)

        fun unavailable(input: DigestInput): List<CorporateEvidence> = buildList {
            input.sheet.accounts.filter { it.type != BrokerAccountType.DFA }.forEach { add(readFailure(it.ref, input.sheet.date)) }
        }

        private fun readFailure(ref: String, day: LocalDate) = CorporateEvidence(
            ref, null, "Не удалось прочитать данные по акциям.", CorporateRole.WARNING, day, null, null,
            values = mapOf(CorporateField.WARNING_CODE to "READ_FAILED"),
        )
    }
}

internal object CorporateRole {
    const val ADJUSTED_CLOSE = "ADJUSTED_CLOSE"
    const val DIVIDEND_CHECK = "DIVIDEND_CHECK"
    const val REPORT_CHECK = "REPORT_CHECK"
    const val DIAGNOSTIC = "DIAGNOSTIC"
    const val WARNING = "WARNING"
}

internal object CorporateField {
    const val CHECK_STATUS = "checkStatus"
    const val LAST_BUY = "lastBuy"
    const val RECORD = "record"
    const val PAYMENT = "payment"
    const val REPORT_PERIOD = "reportPeriod"
    const val PER_SHARE = "perShare"
    const val CURRENCY = "currency"
    const val QUANTITY = "quantity"
    const val SNAPSHOT_AT = "snapshotAt"
    const val ANCHOR_AT = "anchorAt"
    const val RECONCILED_AT = "reconciledAt"
    const val BASIS = "basis"
    const val P0 = "p0"
    const val P1 = "p1"
    const val ADJUSTED_RATIO = "adjustedRatio"
    const val ESTIMATED_AMOUNT = "estimatedAmount"
    const val WARNING_CODE = "warningCode"
    const val EVENT_KIND = "eventKind"
    const val DATE_FIELD = "dateField"
    const val SOURCE_AT = "sourceAt"
    const val UTC_DATE = "utcDate"
    const val MOSCOW_DATE = "moscowDate"
    const val DETECTED_AT = "detectedAt"
}
