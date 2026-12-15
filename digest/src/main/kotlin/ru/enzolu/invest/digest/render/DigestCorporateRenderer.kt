package ru.enzolu.invest.digest.render

import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import ru.enzolu.invest.analytics.corporate.EstimateBasis
import ru.enzolu.invest.digest.corporate.CorporateCoverage
import ru.enzolu.invest.digest.corporate.DateRole
import ru.enzolu.invest.digest.facts.CorporateField
import ru.enzolu.invest.digest.facts.CorporateRole
import ru.enzolu.invest.domain.digest.CorporateEvidence
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.time.MOSCOW

/** Renders local evidence only. Report announcements are instrument-level; payments remain account-scoped. */
internal class DigestCorporateRenderer(private val today: LocalDate, evidence: List<CorporateEvidence>) {
    private val byAccount = evidence.groupBy(CorporateEvidence::accountRef)
    private val reports = mutableSetOf<ReportKey>()

    fun afterMoves(ref: String, moveIds: List<String>, lines: MutableList<String>) {
        val local = byAccount[ref].orEmpty().filter { it.role == CorporateRole.ADJUSTED_CLOSE }.groupBy { it.inputs.firstOrNull() }
        for (id in moveIds) for (row in local[id].orEmpty()) {
            val perShare = row.money(CorporateField.PER_SHARE) ?: continue
            val ratio = row.values[CorporateField.ADJUSTED_RATIO]?.toBigDecimalOrNull()
                ?.takeIf { it.precision() <= NUMBER_PRECISION_LIMIT } ?: continue
            val percent = RuFormat.percentValue(ratio.movePointRight(2)).replace('-', '−')
            lines += "${safe(row.label)} · После последнего дня покупки: дивиденд $perShare на акцию по данным Т-Банка. " +
                "С учётом дивиденда: $percent до налогов, если было право на выплату."
        }
    }

    fun upcoming(ref: String, lines: MutableList<String>) {
        val local = byAccount[ref].orEmpty()
        val seen = reports.toMutableSet()
        val upcoming = local.filter { row -> row.role in DATE_LABELS && (row.reportKey()?.let(seen::add) ?: true) }
        val nearest = upcoming.take(LIMIT)
        if (nearest.isNotEmpty()) {
            lines += "<b>Ближайшие 14 дней по акциям</b>"
            if (nearest.any { it.role == DateRole.PAYMENT.name }) lines += "По графику Т-Банка. Дата зачисления на счёт может отличаться."
            nearest.forEach { row ->
                lines += timelineLine(row)
                row.reportKey()?.let(reports::add)
            }
        }
        if (upcoming.size > LIMIT) lines += "Ещё ${upcoming.size - LIMIT}: /calendar"
        val checks = local.filter { it.role == CorporateRole.DIVIDEND_CHECK || it.role == CorporateRole.REPORT_CHECK }
        val diagnostics = local.filter { it.role == CorporateRole.DIAGNOSTIC }.distinctBy { it.subject to it.values[CorporateField.EVENT_KIND] }
        val notes = CHECK_WARNINGS.mapNotNull { (state, label) ->
            val affected = if (state == CorporateCoverage.AMBIGUOUS) diagnostics
                else checks.filter { it.values[CorporateField.CHECK_STATUS] == state.name }
            if (affected.isEmpty()) return@mapNotNull null
            val date = affected.mapNotNull(CorporateEvidence::checkedAt).maxOrNull()?.let { " (${TIME.format(it)} МСК)" }.orEmpty()
            val count = if (affected.size > 1) " ×${affected.size}" else ""
            "$label$date$count"
        } + local.filter { it.role == CorporateRole.WARNING }.map { safe(it.label).trimEnd('.') }.distinct()
        if (notes.isNotEmpty()) lines += "Календарь по акциям неполный: ${notes.joinToString("; ")}."
        else if (upcoming.isEmpty() && checks.isNotEmpty() && checks.all { it.values[CorporateField.CHECK_STATUS] == CorporateCoverage.EMPTY.name }) {
            lines += "В проверенных расписаниях нет записей о ближайших событиях по акциям."
        }
    }

    private fun timelineLine(row: CorporateEvidence): String {
        val date = row.date?.let(RuFormat::date).orEmpty()
        val prefix = "• $date · ${DATE_LABELS.getValue(row.role)} · ${safe(row.label)}"
        return prefix + when (row.role) {
            DateRole.PAYMENT.name -> {
                val perShare = row.money(CorporateField.PER_SHARE)?.let { "$it на акцию" } ?: "сумма на акцию неизвестна"
                " · $perShare. ${estimate(row)}"
            }
            DateRole.REPORT.name -> row.values[CorporateField.REPORT_PERIOD]?.let { " · ${periodLabel(it)}" }.orEmpty()
            else -> ""
        }
    }

    private fun estimate(row: CorporateEvidence): String {
        val amount = row.money(CorporateField.ESTIMATED_AMOUNT)
        return when (row.values[CorporateField.BASIS]) {
            EstimateBasis.RETAIN.name -> if (amount != null) "Оценка по счёту: $amount до налогов, если сохранить позицию."
                else "Сумма по счёту неизвестна."
            EstimateBasis.HISTORICAL.name -> {
                val observed = row.values[CorporateField.SNAPSHOT_AT]?.let(Instant::parse)
                if (amount != null && observed != null) {
                    "Оценка по счёту: $amount до налогов, по снимку за последний день покупки (${TIME.format(observed)} МСК)."
                } else "Сумма по счёту неизвестна."
            }
            EstimateBasis.RECONSTRUCTED.name -> {
                val day = row.values[CorporateField.LAST_BUY]?.let(LocalDate::parse)
                if (day != null && amount != null && row.values[CorporateField.ANCHOR_AT] != null &&
                    row.values[CorporateField.RECONCILED_AT] != null) {
                    "Оценка по счёту: $amount до налогов, по операциям на ${RuFormat.date(day)}. Остаток сверен по снимкам."
                } else "Сумма по счёту неизвестна."
            }
            EstimateBasis.MISSING_SNAPSHOT.name -> {
                val lastBuy = row.values[CorporateField.LAST_BUY]?.let(LocalDate::parse)
                if (lastBuy != null && lastBuy < today) {
                    "Сумма по счёту неизвестна: нет подтверждённого снимка за последний день покупки."
                } else "Сумма по счёту неизвестна: нет актуального снимка счёта."
            }
            EstimateBasis.MOVEMENT.name -> "Сумма по счёту неизвестна: операции могли изменить позицию в последний день покупки."
            EstimateBasis.INCOMPLETE.name -> "Сумма по счёту неизвестна: снимок или история операций неполны."
            EstimateBasis.TERMS.name -> "Сумма по счёту неизвестна: условия выплаты не позволяют её оценить."
            else -> "Сумма по счёту неизвестна."
        }
    }

    private fun CorporateEvidence.money(field: String): String? {
        val amount = values[field]?.toBigDecimalOrNull()?.takeIf { it.precision() <= NUMBER_PRECISION_LIMIT } ?: return null
        val currency = values[CorporateField.CURRENCY]?.let(::CurrencyCode) ?: return null
        return RuFormat.money(Money(amount, currency))
    }

    private fun periodLabel(value: String): String {
        val fields = value.split(':', limit = 3)
        val year = fields.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.toString() ?: "год не указан"
        val number = fields.getOrNull(2)?.toIntOrNull()
        return when (fields.first()) {
            "PERIOD_TYPE_QUARTER" -> if (number in 1..4) "$number-й квартал $year" else "квартал не указан · $year"
            "PERIOD_TYPE_SEMIANNUAL" -> if (number in 1..2) "$number-е полугодие $year" else "полугодие не указано · $year"
            "PERIOD_TYPE_ANNUAL" -> if (year == "год не указан") "годовой · $year" else "за $year год"
            else -> "период не уточнён · $year"
        }
    }

    private fun safe(value: String): String {
        var end = minOf(value.length, 96)
        if (end < value.length && value[end - 1].isHighSurrogate()) end--
        return escapeHtml(buildString {
            for (i in 0 until end) {
                val c = value[i]
                append(when {
                    c.isWhitespace() || c.isISOControl() || c.category == CharCategory.FORMAT -> ' '
                    c.isHighSurrogate() && (i + 1 == end || !value[i + 1].isLowSurrogate()) -> '�'
                    c.isLowSurrogate() && (i == 0 || !value[i - 1].isHighSurrogate()) -> '�'
                    else -> c
                })
            }
            if (end < value.length) append('…')
        }.trim())
    }

    private fun CorporateEvidence.reportKey(): ReportKey? = if (role == DateRole.REPORT.name) {
        ReportKey(subject, date, values[CorporateField.REPORT_PERIOD])
    } else null

    private data class ReportKey(val subject: String?, val date: LocalDate?, val period: String?)

    private companion object {
        const val LIMIT = 5
        const val NUMBER_PRECISION_LIMIT = 100
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(MOSCOW)
        val DATE_LABELS = mapOf(
            DateRole.LAST_BUY.name to "последний день покупки",
            DateRole.RECORD.name to "дата реестра",
            DateRole.PAYMENT.name to "дата выплаты по графику",
            DateRole.REPORT.name to "публикация отчёта по графику",
        )
        val CHECK_WARNINGS = mapOf(
            CorporateCoverage.UNCHECKED to "ещё не проверено",
            CorporateCoverage.FAILED to "проверка не удалась",
            CorporateCoverage.STALE to "данные устарели",
            CorporateCoverage.PARTIAL to "проверен не весь период",
            CorporateCoverage.AMBIGUOUS to "противоречивые или неоднозначные данные",
        )
    }
}
