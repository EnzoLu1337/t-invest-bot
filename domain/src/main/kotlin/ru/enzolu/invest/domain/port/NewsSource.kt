package ru.enzolu.invest.domain.port

import java.time.Instant

data class Headline(val id: Int, val title: String, val publishedAt: Instant)
data class NewsPage(val items: List<Headline>, val partial: Boolean)

data class Publication(val quote: String, val fetchedAt: Instant) {
    init { require(quote.isNotBlank() && quote.length <= 300) }
}

fun interface NewsSource {
    fun headlines(): NewsPage
    fun article(expected: Headline): Publication? = null
}

fun interface CbrEvents {
    fun events(now: Instant): NewsPage
}
