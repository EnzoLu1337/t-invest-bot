package ru.enzolu.invest.digest.render

import ru.enzolu.invest.digest.analysis.ArticleFinding
import ru.enzolu.invest.digest.analysis.ArticleMetric
import ru.enzolu.invest.digest.analysis.CandidateFacts
import ru.enzolu.invest.digest.analysis.InsightState
import ru.enzolu.invest.domain.port.ArticleSource
import ru.enzolu.invest.digest.analysis.IssuerMentions
import ru.enzolu.invest.digest.analysis.ReviewTarget
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.time.moscowDate

private fun Money.compact(): String =
    if (amount.abs() < 1_000_000.toBigDecimal()) RuFormat.money(this)
    else "${RuFormat.number(amount.movePointLeft(6), 1)} млн ${currency.code}"

internal fun InsightState.summary(items: List<ReviewTarget>, shares: Set<InstrumentUid>,
    issuerIds: Map<String, String>, facts: List<CandidateFacts>) = buildString {
    if (items.isEmpty()) return@buildString
    val tickers = items.associate { it.uid to safeText(it.ticker) }
    if (shares.isNotEmpty()) {
        append("\n\n<b>Финансы акций · Т-Инвестиции</b>")
        val snapshot = figures
        if (snapshot == null) append(" · нет сводки за неделю")
        else {
            append("\nЗа последние 12 месяцев · проверено ${RuFormat.date(snapshot.checkedAt.moscowDate())}")
            for (fact in facts.filter { it.uid in shares }) {
                append("\n${tickers.getValue(fact.uid)} · ")
                val data = fact.figures
                if (data == null) {
                    append("нет точного совпадения")
                    continue
                }
                val risk = buildList {
                    if (Ttm.PROFIT in fact.negative) add("убыток")
                    if (Ttm.EBITDA in fact.negative) add("отрицательная EBITDA")
                    if (Ttm.FCF in fact.negative) add("отрицательный свободный денежный поток")
                }
                if (risk.isNotEmpty()) append("<b>Риск</b> · " + risk.joinToString() + "\n")
                val labels = mapOf(Ttm.REVENUE to "выручка", Ttm.PROFIT to "прибыль", Ttm.EBITDA to "EBITDA",
                    Ttm.FCF to "свободный поток")
                append(labels.entries.joinToString(" · ") { (key, label) ->
                    "$label ${data.amounts[key]?.compact() ?: "н/д"}"
                })
            }
        }
    }
    if (shares.isNotEmpty()) {
        val covered = facts.filter { it.issuer != null }
        append("\n\n")
        when {
            covered.isEmpty() -> append("<b>Отчёты компаний</b> · Нет совпадений по тикеру и ISIN.")
            reportsUnavailable -> append("Отчёты компаний недоступны.")
            else -> {
                append("<b>Отчёты компаний</b> · проверено за неделю ${covered.count { it.report != null }} из ${shares.size}")
                append("\nСтрелка показывает изменение год к году.")
                for (fact in covered) {
                    val report = fact.report
                    if (report == null) {
                        append("\n${fact.issuer} · нет проверки за неделю")
                        continue
                    }
                    append("\n${report.reportLink()} · проверено ${RuFormat.date(report.checkedAt.moscowDate())}")
                    for ((metric, reading) in report.figures.toSortedMap()) {
                        append("\n${metric.label()} ")
                        reading.prior?.let { append("${metric.format(it, report.issuer)} → ") }
                        append(metric.format(reading.value, report.issuer))
                    }
                }
            }
        }
    }
    append("\n\n<b>Публикации Мосбиржи</b>")
    val feed = news
    if (feed == null) append(" · нет сводки за сегодня")
    else {
        append(" · ${RuFormat.date(feed.checkedAt.moscowDate())}")
        if (feed.page.partial) append(" · неполная лента")
        val issuers = IssuerMentions(issuerIds)
        val related = recent.mapNotNull { row ->
            val exact = facts.filter { row.id in it.publicationIds }.map { tickers.getValue(it.uid) }
            val names = issuers.inTitle(row.title).map(::safeText)
            when {
                exact.isNotEmpty() -> row to exact.joinToString()
                names.isNotEmpty() -> row to "возможно, об эмитенте ${names.joinToString()}"
                else -> null
            }
        }.sortedByDescending { (row, _) -> facts.any { row.id in it.publicationIds } }
        if (related.isEmpty()) append("\nНа первой странице за три дня совпадений нет.")
        else {
            append("\nЗа три дня. ISS и сайт Мосбиржи имеют одного издателя.")
            for ((row, names) in related.take(3)) {
                append("\n$names · ${RuFormat.date(row.publishedAt.moscowDate())} · " +
                    "<a href=\"https://www.moex.com/n${row.id}\">${safeText(row.title)}</a>")
                val fact = facts.singleOrNull { row.id in it.findings }
                val finding = fact?.findings?.get(row.id)
                append("\n")
                when {
                    finding != null -> append("${tickers.getValue(finding.uid)} · ${finding.description()}")
                    !has(row.id, ArticleSource.ISS) -> append("Только заголовок.")
                    !has(row.id, ArticleSource.WEBSITE) -> append("Доступен только ISS. Сверка не завершена.")
                    else -> append("Сопоставимого показателя по бумаге нет.")
                }
            }
        }
    }
}

private fun ArticleFinding.description(): String {
    val value = percent?.let(RuFormat::quantity) ?: return "Есть расхождение в числах. Нужна проверка."
    val label = when (metric) {
        ArticleMetric.MAIN_LIMIT -> "Лимит основной сессии +$value% от расчётной цены"
        ArticleMetric.MARKET_RISK_UPPER, ArticleMetric.MARKET_RISK_LOWER -> "Ставка рыночного риска $value%"
        ArticleMetric.REPO_UPPER -> "Верхняя граница РЕПО Y0/Y1Dt $value%"
        ArticleMetric.REPO_LOWER -> "Нижняя граница РЕПО Y0/Y1Dt $value%"
    }
    val time = minute?.let { " $it МСК" }.orEmpty()
    return "$label · ${RuFormat.date(date)}$time · сверено"
}
