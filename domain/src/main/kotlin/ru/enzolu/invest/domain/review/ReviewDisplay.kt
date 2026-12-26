package ru.enzolu.invest.domain.review

import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The archive stores only the stable reason code, never exception or provider text. */
enum class ReviewFailure(val description: String) {
    REVIEW_FAILED("Не удалось подготовить ревью."),
    REVIEW_VALIDATION_FAILED("Не удалось завершить локальную проверку ответа ИИ."),
    REVIEW_HISTORY_FAILED("Не удалось прочитать историю рекомендаций."),
    REVIEW_ASSESSMENT_FAILED("Не удалось сопоставить решения с портфелем и проверить условия сделок."),
    REVIEW_REPORT_FAILED("Не удалось сформировать отчёт по ревью."),
    REVIEW_PUBLICATION_FAILED("Не удалось сохранить результат ревью."),
}

data class ReviewDisplay(
    val title: String,
    val time: String,
    val coverage: String,
    val decisions: String,
    val reason: String?,
    val policy: String? = null,
    val news: String? = null,
    val selection: String? = null,
    val transport: String? = null,
    val assessment: List<String> = emptyList(),
    val actionLabels: List<String> = emptyList(),
) {
    fun summary(attempt: Int) = listOfNotNull(
        listOf(time, coverage, decisions, "Попытка $attempt").joinToString(" · "),
        policy, transport, reason, news, selection,
        *assessment.toTypedArray(),
    ).joinToString("\n")
}

private val moscow = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Moscow"))

internal fun PortfolioReviewReport.describeReview() = ReviewDisplay(
    title = when (status) {
        ReviewRunStatus.BLOCKED -> "Ревью остановлено"
        ReviewRunStatus.FAILED -> "Ошибка ревью"
        ReviewRunStatus.SUCCEEDED -> "Ревью завершено"
        ReviewRunStatus.RUNNING -> "Ревью выполняется"
    },
    transport = transport.label.takeUnless { status == ReviewRunStatus.RUNNING },
    time = moscow.format(capturedAt) + " МСК",
    coverage = if (!marketNewsEnabled) "Проверка рынка и новостей отключена" else when (coverage) {
        ReviewCoverage.VERIFIED -> "Рыночные показатели проверены"
        ReviewCoverage.PARTIAL -> "Данные частичные"
        ReviewCoverage.UNAVAILABLE -> "Нет проверенных данных"
    },
    news = if (!marketNewsEnabled) null else news?.let {
        "Ленты новостей · Мосбиржа — ${it.exchange.label} · ЦБ — ${it.centralBank.label}"
    } ?: "Сведения о лентах не сохранены",
    selection = when (candidatesRequested) {
        false -> "Поиск новых бумаг отключён"
        true -> candidates.filterNot { it.held }.distinctBy { it.code }.size.let { size ->
            val count = if (size == 0) "Новых кандидатов нет" else "Новых кандидатов — $size"
            listOfNotNull(count, screenMessage ?: "/ideas".takeIf { size == 0 }).joinToString(" · ")
        }
        null -> null
    },
    decisions = if (decisions.isEmpty()) "Решений нет" else "Решений — ${decisions.size}",
    actionLabels = decisions.map {
        when (it.action) {
            ReviewAction.BUY -> "Идея покупки"
            ReviewAction.SELL -> "Идея продажи"
            ReviewAction.REPLACE -> "Идея замены"
            ReviewAction.REBALANCE -> "Пересмотреть доли"
            ReviewAction.HOLD -> "Держать"
            ReviewAction.WATCH -> "Наблюдать"
        }
    },
    policy = if (draftPolicy) "Черновик политики · решения предварительные, покупка новых бумаг отключена" else null,
    assessment = assessmentForDisplay(),
    reason = ReviewFailure.entries.firstOrNull { it.name == blockedReason }?.description ?: when (blockedReason) {
        null -> null
        "VALIDATION_FAILED" -> "Ответ ИИ не прошёл проверку" + validationFailure?.description().orEmpty() +
            ". Если повтор недоступен, запустите новое ревью."
        "PROVIDER_FAILED", "NETWORK_ERROR", "SERVER_ERROR", "HTTP_ERROR", "TIMEOUT" ->
            "Сервис ИИ недоступен. Повторите ревью позже."
        "RATE_LIMITED", "DAILY_LIMIT" -> "Достигнут лимит запросов к ИИ. Дождитесь его обновления."
        "LEDGER_UNAVAILABLE" -> "Не удалось проверить лимит запросов к ИИ."
        "INPUT_TOO_LARGE" -> "Слишком много данных для ИИ. Сократите выборку счетов или отключите кандидатов."
        "RESPONSE_TOO_LARGE", "INVALID_RESPONSE", "INVALID_ENVELOPE" -> "Сервис ИИ вернул неподходящий формат ответа."
        "REVIEW_INPUT_EXPIRED" -> "Снимок этой попытки недоступен. Запустите новое ревью."
        "REVIEW_ALREADY_SUCCEEDED" -> "Ревью уже завершено."
        "REVIEW_BUSY" -> "Другая проверка уже выполняется."
        "Проверенные данные рынка и новостей недоступны" ->
            "Не удалось подтвердить рыночные данные. Обновите рынок и запустите ревью заново."
        "ИИ-комментарий отключён", "DISABLED" -> "ИИ-комментарий отключён."
        "Не найден выбранный счёт" -> "Выбранный счёт недоступен. Обновите портфель."
        "Данных или утверждённой политики недостаточно для ревью", "DATA_OR_POLICY" ->
            "Проверьте полноту портфеля и доступность политики."
        else -> if (blockedReason.startsWith("Снимок портфеля") || blockedReason.startsWith("Выбранный счёт") ||
            blockedReason.startsWith("Свежий полный снимок")) "Нужен свежий полный снимок. Обновите портфель."
        else "Ревью не удалось выполнить. Проверьте статус источников."
    },
)

/** Older reports can have a summary but no saved line for an individual holding.
 * Only flag missing display rows. Never reconstruct evidence or terms from text.
 */
private fun PortfolioReviewReport.assessmentForDisplay(): List<String> {
    if (status != ReviewRunStatus.SUCCEEDED) return emptyList()
    val saved = tradeAssessment ?: return listOf("Условия сделок в этом архиве не сохранены.")
    val observations = decisions.mapNotNull { item ->
        if (item.action != ReviewAction.WATCH && item.action != ReviewAction.HOLD) return@mapNotNull null
        candidates.singleOrNull {
            it.held && it.accountRef == item.accountRef && it.instrumentRef == item.instrumentRef
        }
    }.distinctBy { it.accountRef to it.instrumentRef }
    // A ticker may belong to more than one holding. Do not assign a partial row to a particular UID.
    val missing = observations.groupBy { "${it.code} · ${it.accountRef} · " }.mapNotNull { (prefix, holdings) ->
        val count = saved.count { it.startsWith(prefix) }
        when {
            count >= holdings.size -> null
            holdings.size > 1 -> "${prefix}для бумаг с этим тикером сохранены не все оценки."
            else -> "${prefix}в архиве нет оценки условий покупки и продажи."
        }
    }
    return saved + missing
}

private fun ValidationFailure.description(): String {
    val field = when (section) {
        "headline" -> "выводы"
        "changes" -> "изменения"
        "watch" -> "наблюдения"
        "trades" -> "сделки"
        "review" -> "решения"
        else -> "входные данные"
    }
    val issue = when (code) {
        "HEADLINE_COUNT", "ITEM_COUNT" -> "недопустимое число пунктов"
        "UNKNOWN_FACT", "EVIDENCE_COUNT" -> "не подтверждены опорные факты"
        "UNCITED_REFERENCE", "INVALID_REFERENCE" -> "неверная ссылка на факт"
        "WRONG_INSTRUMENT", "UNKNOWN_INSTRUMENT", "DUPLICATE_INSTRUMENT" -> "неверно указан инструмент"
        "CROSS_ACCOUNT" -> "смешаны данные разных счетов"
        "INVALID_REPLACEMENT" -> "не подтверждены обе стороны замены"
        "UNSUPPORTED_NUMBER" -> "число без ссылки на факт"
        "DUPLICATE_TEXT" -> "повторяется вывод"
        "UNADMITTED_ACTION", "UNAVAILABLE_CANDIDATE" -> "действие не допущено"
        "INVALID_TEXT", "MISSING_PROSE" -> "недопустимый текст"
        "INVALID_CODES", "DUPLICATE_FACT" -> "конфликт обозначений во входных данных"
        else -> "изменение не подтверждено данными"
    }
    return " ($field${ordinal?.let { ", пункт $it" }.orEmpty()} — $issue)"
}
