package ru.enzolu.invest.digest.render

import java.time.Instant
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.RatingStage
import ru.enzolu.invest.domain.time.moscowDate

fun ratingStageLabel(stage: RatingStage?) = when (stage) {
    null -> "причина ошибки не сохранена"
    RatingStage.CONNECTION -> "нет соединения с сервисом"
    RatingStage.BUSY -> "сервис занят"
    RatingStage.BROWSER_START -> "браузер не запустился"
    RatingStage.NAVIGATION -> "страница не открылась"
    RatingStage.CHALLENGE -> "доступ ограничен"
    RatingStage.TIMEOUT -> "истекло время ожидания"
    RatingStage.SEARCH_FAILED -> "ошибка поиска"
    RatingStage.REGISTRY_ERROR -> "реестр ЦБ вернул ошибку поиска"
    RatingStage.INVALID_ENVELOPE -> "неполный или неверный ответ"
    RatingStage.PARSER_REJECTED -> "запись не прошла проверку"
    RatingStage.AGENCY_UNAVAILABLE -> "агентство недоступно"
    RatingStage.AGENCY_MISMATCH -> "расхождение с агентством"
    RatingStage.AGENCY_BUDGET -> "исчерпан лимит запросов к агентству"
    RatingStage.NO_RATING -> "рейтинг не найден"
    RatingStage.INFORMATIONAL -> "только для справки"
    RatingStage.CONFIRMED -> "подтверждено агентством"
}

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
            rows == null -> {
                val reason = ratingStageLabel(check.stage?.takeIf { it.failed })
                add("$code · проверка не удалась · $reason · ${RuFormat.date(checked)}$age")
            }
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
