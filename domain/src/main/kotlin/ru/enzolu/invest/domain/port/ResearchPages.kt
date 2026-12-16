package ru.enzolu.invest.domain.port

import java.time.Instant
import java.time.LocalDate

enum class RateSource(val url: String) {
    CBR("https://www.cbr.ru/currency_base/daily/"),
    FINMARKET("https://www.finmarket.ru/currency/rates/"),
}

data class FetchedPage(val url: String, val text: String, val fetchedAt: Instant)
data class RateRow(val code: String, val raw: String, val quote: String)
data class RateTable(val page: FetchedPage, val date: LocalDate, val rows: List<RateRow>)

/** Only public pages with fixed hosts. No user-provided URLs or portfolio arguments. */
interface ResearchPages {
    fun keyDecision(): FetchedPage? = null
    fun keyTable(): FetchedPage? = null
    fun rates(source: RateSource): RateTable?
    fun mirror(item: Headline): FetchedPage?
}

const val KEY_DECISION = "https://www.cbr.ru/press/keypr/"
const val KEY_TABLE = "https://www.cbr.ru/hd_base/KeyRate/"

data class RateExtraction(val quote: String, val date: String, val rate: String)

interface KeyRateSearch {
    fun findTable(): Boolean
    fun extract(text: String): RateExtraction?
}
