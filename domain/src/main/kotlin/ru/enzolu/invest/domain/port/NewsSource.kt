package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate

data class Headline(val id: Int, val title: String, val publishedAt: Instant)
data class NewsPage(val items: List<Headline>, val partial: Boolean)

data class Publication(val quote: String, val fetchedAt: Instant) {
    init { require(quote.isNotBlank() && quote.length <= 300) }

    companion object {
        private const val METHODOLOGY = "В соответствии с Методикой определения НКО НКЦ (АО) риск-параметров " +
            "фондового рынка и рынка депозитов ПАО Московская Биржа "

        fun candidate(text: String, fetchedAt: Instant): Publication? {
            val body = text.removePrefix(METHODOLOGY)
            val quote = if (body.length <= 300) body else body.take(300).substringBeforeLast(' ', "").trimEnd()
            return quote.takeIf { it.isNotBlank() && it.none { c -> c.isISOControl() || c.category == CharCategory.FORMAT } }
                ?.let { Publication(it, fetchedAt) }
        }
    }
}

fun interface NewsSource {
    fun headlines(): NewsPage
    fun confirmsOfzAuction(expected: Headline, date: LocalDate, issues: Set<String>): Boolean = false
    fun article(expected: Headline): Publication? = null
    fun candidateArticle(expected: Headline): Publication? = article(expected)
}

fun interface CbrEvents {
    fun events(now: Instant): NewsPage
}
