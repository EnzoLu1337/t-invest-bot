package ru.enzolu.invest.digest.analysis

import java.math.BigDecimal
import java.time.LocalDate
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.port.FundCandidate
import ru.enzolu.invest.domain.port.FundCatalogue
import ru.enzolu.invest.domain.port.FundNeed
import ru.enzolu.invest.domain.port.FundScreen
import ru.enzolu.invest.domain.port.ListingDescriptions

class FundScreener(
    private val catalogue: FundCatalogue,
    private val descriptions: ListingDescriptions,
    private val bars: (String, LocalDate, LocalDate) -> List<DailyBar>,
) {
    /** Resolve a screened UID back to the exact catalogue listing. */
    fun listing(uid: ru.enzolu.invest.domain.instrument.InstrumentUid): ru.enzolu.invest.domain.port.FundListing? =
        catalogue.funds().singleOrNull { it.uid == uid }

    /** Read exact MOEX security metadata for a screened fund. */
    fun securityInfo(listing: ru.enzolu.invest.domain.port.FundListing): ru.enzolu.invest.domain.market.SecurityInfo? =
        descriptions.listingInfo(listing.ticker, listing.isin)

    /** Read one exact TQBR close used for candidate admission. */
    fun bar(listing: ru.enzolu.invest.domain.port.FundListing, date: LocalDate): DailyBar? =
        bars(listing.ticker, date, date).singleOrNull { it.secid == listing.ticker &&
            it.board == "TQBR" && it.date == date }

    fun select(week: LocalDate, date: LocalDate, need: FundNeed, minimum: BigDecimal, limit: Int,
        eligible: (FundCandidate) -> Boolean): FundScreen {
        val listings = catalogue.funds().sortedBy { it.ticker }
        require(listings.size in 1..100)
        val fees = listings.mapNotNull { it.fee }.sorted()
        val median = if (fees.size < 3) null else
            (fees[(fees.size - 1) / 2] + fees[fees.size / 2]).divide(BigDecimal.TWO)
        val dates = generateSequence(date, MarketCalendar::previousTradingDay).take(20).toList()
        val complete = listings.mapNotNull { listing ->
            val series = bars(listing.ticker, dates.last(), date).sortedByDescending { it.date }
            if (series.map { it.date } != dates || series.any { it.secid != listing.ticker || it.board != "TQBR" ||
                    it.unit != QuoteUnit.CURRENCY || (it.tradedValue?.signum() ?: -1) < 0 }) return@mapNotNull null
            val average = InstrumentStats.of(series)?.averageTradedValue20 ?: return@mapNotNull null
            listing to average
        }
        require(complete.isNotEmpty())
        val shortlist = complete.filter { (_, average) -> average >= minimum && average.signum() > 0 }
            .map { (listing, average) ->
                FundCandidate(listing, average, minimum.signum() > 0 && average >= minimum * BigDecimal.TWO,
                    median != null && listing.fee?.let { it < median } == true)
            }.sortedWith(compareByDescending<FundCandidate> { it.score }.thenByDescending { it.turnover }
            .thenBy { it.listing.ticker }).take(15)
        // Owner restrictions never affect which symbols reach the exchange.
        val checked = shortlist.mapNotNull { item ->
            val listing = item.listing
            val info = descriptions.listingInfo(listing.ticker, listing.isin) ?: return@mapNotNull null
            if (info.secid != listing.ticker || info.qualifiedOnly == null || info.hasDefault || info.hasTechnicalDefault ||
                info.securityType !in setOf("exchange_ppif", "etf_ppif")) return@mapNotNull null
            item.copy(listing = listing.copy(qualifiedOnly = listing.qualifiedOnly || info.qualifiedOnly == true))
        }
        return FundScreen(week, date, need, listings.size, shortlist.size, median, checked.filter(eligible).take(limit))
    }
}
