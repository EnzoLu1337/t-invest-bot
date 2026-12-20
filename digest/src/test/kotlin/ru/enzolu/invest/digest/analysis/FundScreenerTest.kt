package ru.enzolu.invest.digest.analysis

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.port.FundListing
import ru.enzolu.invest.domain.port.FundNeed

class FundScreenerTest {
    private val date = LocalDate.parse("2026-12-16")
    private val rows = (1..4).map {
        FundListing(InstrumentUid("uid$it"), "F$it", "isin$it", "Fund $it", null, "equity", false,
            true, it.takeIf { n -> n < 4 }?.toBigDecimal())
    }
    private var series: (List<DailyBar>) -> List<DailyBar> = { it }
    private var type = "exchange_ppif"
    private val lookups = mutableListOf<String>()
    private fun select(listings: List<FundListing> = rows, include: Boolean = true) =
        FundScreener({ listings }, { ticker, _ ->
            lookups.add(ticker)
            SecurityInfo(ticker, "issuer", null, null, false, false, Instant.EPOCH, type, qualifiedOnly = false)
        }, { code, _, end ->
            series(generateSequence(end, MarketCalendar::previousTradingDay).take(20).map {
                DailyBar(code, "TQBR", it, 1.toBigDecimal(), QuoteUnit.CURRENCY, 200.toBigDecimal())
            }.toList())
        }).select(date.minusDays(2), date, FundNeed.UNDERWEIGHT, 100.toBigDecimal(), 5) { include }

    @Test fun `missing fees get no bonus and three positive observations are required`() {
        val result = select(rows.reversed())
        result.candidates.map { it.listing.ticker } shouldBe listOf("F1", "F2", "F3", "F4")
        result.medianFee shouldBe 2.toBigDecimal()
        result.candidates.map { it.score } shouldBe listOf(3, 2, 2, 2)
        select(rows.take(2)).medianFee shouldBe null
        select(rows.take(2)).candidates.first().score shouldBe 2
    }

    @Test fun `public research is bounded and independent of private eligibility`() {
        val many = (1..25).map { rows.first().copy(uid = InstrumentUid("i$it"), ticker = "F$it", isin = "isin$it") }
        select(many, false).candidates.size shouldBe 0
        val order = lookups.toList()
        order.size shouldBe 15
        lookups.clear()
        select(many.reversed()).candidates.size shouldBe 5
        lookups shouldBe order
    }

    @Test fun `reject partial wrong venue stale and non fund data`() {
        shouldThrow<IllegalArgumentException> { select(emptyList()) }
        series = { it.dropLast(1) }
        shouldThrow<IllegalArgumentException> { select() }
        series = { bars -> bars.map { it.copy(board = "SPBRU") } }
        shouldThrow<IllegalArgumentException> { select() }
        series = { bars -> bars.map { it.copy(date = it.date.minusDays(1)) } }
        shouldThrow<IllegalArgumentException> { select() }
        series = { bars -> bars.map { it.copy(tradedValue = null) } }
        shouldThrow<IllegalArgumentException> { select() }
        series = { it }
        type = "common_share"
        select().candidates.size shouldBe 0
    }

    @Test fun `complete but illiquid histories allow an empty result`() {
        series = { bars -> bars.map { it.copy(tradedValue = 50.toBigDecimal()) } }
        select().candidates.size shouldBe 0
    }

    @Test fun `exact listing metadata and close are available for candidate admission`() {
        val screener = FundScreener({ rows }, { ticker, isin ->
            ticker shouldBe "F1"
            isin shouldBe "isin1"
            SecurityInfo(ticker, "issuer", null, null, false, false, Instant.EPOCH,
                "exchange_ppif", qualifiedOnly = false)
        }) { code, _, end ->
            listOf(DailyBar(code, "TQBR", end, 12.toBigDecimal(), QuoteUnit.CURRENCY, 200.toBigDecimal()))
        }
        val listing = screener.listing(InstrumentUid("uid1"))!!
        screener.securityInfo(listing)!!.secid shouldBe "F1"
        screener.bar(listing, date)!!.close shouldBe 12.toBigDecimal()
        screener.listing(InstrumentUid("missing")) shouldBe null
    }
}
