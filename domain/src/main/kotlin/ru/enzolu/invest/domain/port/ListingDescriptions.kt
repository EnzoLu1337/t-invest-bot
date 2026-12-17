package ru.enzolu.invest.domain.port

import ru.enzolu.invest.domain.market.SecurityInfo

/** Require an exact ISIN and explicit absence of default and technical default. */
fun interface ListingDescriptions {
    fun listingInfo(ticker: String, isin: String): SecurityInfo?
}
