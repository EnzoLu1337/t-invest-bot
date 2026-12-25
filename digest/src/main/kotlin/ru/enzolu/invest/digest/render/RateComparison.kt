package ru.enzolu.invest.digest.render

import java.math.BigDecimal
import java.time.LocalDate
import java.time.Clock
import ru.enzolu.invest.digest.analysis.Claim
import ru.enzolu.invest.digest.analysis.ClaimAge
import ru.enzolu.invest.digest.analysis.ClaimInput
import ru.enzolu.invest.digest.analysis.ClaimVerifier
import ru.enzolu.invest.digest.analysis.ResearchBudget
import ru.enzolu.invest.digest.analysis.Verification
import ru.enzolu.invest.domain.port.RateSource
import ru.enzolu.invest.domain.port.RateTable
import ru.enzolu.invest.domain.port.ResearchPages

private val currencies = listOf("USD", "EUR", "CNY")

internal fun fxState(stored: BigDecimal, primary: BigDecimal?, others: List<BigDecimal>): String = when {
    stored.signum() <= 0 -> "INVALID"
    (listOfNotNull(primary) + others).any { it.compareTo(stored) != 0 } -> "CONFLICT"
    primary == null -> "NO_PRIMARY"
    else -> "MATCH"
}

internal class RateVerification(
    val claims: List<Claim>,
    private val tables: List<RateTable>,
    private val failed: Boolean,
    private val limited: Boolean,
) {
    fun check(code: String, date: LocalDate, stored: BigDecimal, windows: List<BigDecimal>): String {
        val official = tables.singleOrNull { it.page.url == RateSource.CBR.url }
        val sameDay = claims.filter { it.input.topic == code && it.input.eventDate == date }
        val primary = sameDay.firstOrNull { it.input.url == RateSource.CBR.url }?.value ?: windows.firstOrNull()
        val state = fxState(stored, primary, sameDay.mapNotNull { it.value } + windows)
        if (state == "CONFLICT" || state == "INVALID") return state
        if (tables.any { it.date == date && it.rows.count { row -> row.code == code } > 1 }) return "DUPLICATE"
        return when {
            state == "MATCH" -> state
            failed -> "SOURCE_ERROR"
            limited -> "BUDGET"
            official != null && official.date != date -> "DATE_MISMATCH"
            official?.rows?.any { it.code == code } == true -> "NOT_VERIFIED"
            else -> state
        }
    }
}

internal fun readRates(pages: ResearchPages, clock: Clock, query: ResearchBudget.Query?): RateVerification {
    var failed = false
    var limited = false
    val tables = RateSource.entries.mapNotNull { source ->
        val cached = pages is DigestMarketChecks && pages.attempted(source)
        var attempted = cached
        val table = try {
            if (cached) pages.rates(source) else query?.page {
                attempted = true
                pages.rates(source)
            }
        } catch (_: Exception) {
            if (source == RateSource.CBR) failed = true
            null
        }
        if (source == RateSource.CBR) {
            limited = !attempted
            if (pages is DigestMarketChecks && pages.failed(source)) failed = true
        }
        table?.takeIf { it.page.url == source.url }
    }
    return RateVerification(verifiedRateRows(tables, clock), tables, failed, limited)
}

internal fun fxExplanation(state: String): String = when (state) {
    "CONFLICT" -> "расхождение значений за одну дату"
    "SOURCE_ERROR" -> "ошибка источника ЦБ"
    "BUDGET" -> "исчерпан лимит проверок"
    "DATE_MISMATCH" -> "у курса ЦБ другая дата действия"
    "DUPLICATE" -> "дублирующиеся строки курса за одну дату"
    "STALE" -> "курс устарел или ещё не действует"
    "INVALID" -> "неверное значение или единица измерения"
    "NOT_VERIFIED" -> "строка ЦБ не прошла проверку"
    "MATCH" -> "совпадает"
    else -> "нет курса ЦБ за эту дату"
}

internal fun verifiedRateRows(tables: List<RateTable>, clock: Clock): List<Claim> {
    val inputs = tables.flatMap { table ->
        currencies.mapNotNull { code ->
            val row = table.rows.singleOrNull { it.code == code } ?: return@mapNotNull null
            ClaimInput(table.page.url, row.quote, "CBR:$code:${table.date}", row.raw, "RUB", table.date,
                topic = code, statement = "Официальный курс $code")
        }
    }
    return ClaimVerifier.verify(inputs, tables.map { it.page }, clock.instant())
        .filter { it.verification != Verification.UNVERIFIED }
}

internal fun compareRates(pages: ResearchPages, clock: Clock, budget: ResearchBudget): String {
    val query = budget.query() ?: return "Лимит проверок курсов исчерпан."
    val verified = readRates(pages, clock, query).claims
    return buildString {
        append("<b>Сверка официальных курсов</b>\nРублей за единицу валюты. Даты действия по Москве.")
        for (src in RateSource.entries) {
            val label = if (src == RateSource.CBR) "Банк России" else "Финмаркет"
            val evidence = verified.filter { it.input.url == src.url }
            append("\n\n")
            if (evidence.isEmpty()) {
                append("$label недоступен или нет проверенных строк.")
                continue
            }
            val first = evidence.first()
            append("<a href=\"${src.url}\">$label</a> · ${RuFormat.date(checkNotNull(first.input.eventDate))}")
            when (first.freshness) {
                ClaimAge.BACKGROUND -> append(" · Архив")
                ClaimAge.UPCOMING -> append(" · ещё не действует")
                else -> Unit
            }
            if (first.verification == Verification.REPORTED) append(" · сообщение издания")
            for (claim in evidence) {
                append("\n${claim.input.topic} · ${RuFormat.number(claim.value!!, 4)} ₽")
            }
        }
        append("\n")
        for (code in currencies) {
            val pair = verified.filter { it.input.topic == code }
            val status = when {
                pair.size < 2 -> "Недостаточно данных"
                pair.first().input.eventDate != pair.last().input.eventDate -> "Разные даты, сравнение пропущено"
                pair.any { it.verification == Verification.CONTESTED } -> "Расхождение, проверьте источники"
                else -> "Курсы совпадают"
            }
            append("\n$code · $status")
        }
        append("\n\nФинмаркет публикует данные Банка России. Это сверка передачи данных.")
    }
}
