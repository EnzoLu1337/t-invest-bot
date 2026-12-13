package ru.enzolu.invest.digest.render

import java.time.Instant
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.time.moscowDate

internal fun registryRatingLines(checks: Collection<RatingCheck>, asOf: Instant): List<String> = buildList {
    val today = asOf.moscowDate()
    if (checks.isEmpty()) return@buildList
    add("<b>Рейтинги выпусков по данным ЦБ</b>")
    for (check in checks.distinctBy { it.isin }.sortedBy { it.isin }) {
        val checked = check.checkedAt.moscowDate()
        val age = if (checked < today.minusDays(1)) " · данные устарели" else ""
        val suffix = " · проверка ${RuFormat.date(checked)}$age"
        val code = escapeHtml(check.isin)
        val confirmed = check.confirmedAssignment(asOf)
        val rows = check.rows
        when {
            rows == null -> add("$code · проверка не удалась · ${RuFormat.date(checked)}")
            rows.isEmpty() -> add("$code · выпуск не найден$suffix")
            else -> for (row in rows.sortedBy { it.agency }) {
                val grade = if (row.withdrawn) "рейтинг отозван" else escapeHtml(row.grade ?: "нет данных")
                val note = buildString {
                    if (row.structuredFinance) append(" · структурированное финансирование")
                    val actions = row.action.split(',')
                    if ("DG" in actions) append(" · понижение")
                    if ("UP" in actions) append(" · повышение")
                }
                val status = if (row == confirmed) "подтверждено НКР ${RuFormat.date(requireNotNull(row.confirmedAt).moscowDate())}"
                    else "справочно"
                add("$code · ${escapeHtml(row.agency)} · $grade · ${RuFormat.date(row.published)}$note$suffix · $status")
            }
        }
    }
}
