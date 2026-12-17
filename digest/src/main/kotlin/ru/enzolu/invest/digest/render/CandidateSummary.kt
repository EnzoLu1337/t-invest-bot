package ru.enzolu.invest.digest.render

import ru.enzolu.invest.digest.analysis.InsightState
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
    issuerIds: Map<String, String>) = buildString {
    if (items.isEmpty()) return@buildString
    val tickers = items.associate { it.uid to safeText(it.ticker) }
    val facts = facts(items, shares)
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
            append("\nЗаголовки за три дня. Содержание не проверено.")
            for ((row, names) in related.take(3)) {
                append("\n$names · ${RuFormat.date(row.publishedAt.moscowDate())} · " +
                    "<a href=\"https://www.moex.com/n${row.id}\">${safeText(row.title)}</a>")
            }
        }
    }
}
