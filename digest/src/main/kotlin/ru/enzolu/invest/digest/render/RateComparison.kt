package ru.enzolu.invest.digest.render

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

internal fun verifiedRates(pages: ResearchPages, clock: Clock, query: ResearchBudget.Query): List<Claim> {
    val tables = RateSource.entries.mapNotNull { source ->
        val table = try { query.page { pages.rates(source) } } catch (_: Exception) { null }
        table?.takeIf { it.page.url == source.url }
    }
    return verifiedRateRows(tables, clock)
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
    val verified = verifiedRates(pages, clock, query)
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
