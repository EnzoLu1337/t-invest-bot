package ru.enzolu.invest.digest.analysis

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.math.MathContext
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.InMemoryMarketBreadth
import ru.enzolu.invest.digest.collect.inMemoryMarketStore
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

class MarketOverviewTest {
    // Friday 2026-10-30 19:05 MSK.
    private val now = Instant.parse("2026-10-30T16:05:00Z")
    private val breadth = InMemoryMarketBreadth()
    private val commodities = ru.enzolu.invest.digest.collect.InMemoryCommodityFutures()
    private val store = inMemoryMarketStore(breadth, commodities)
    private val overview = MarketOverview(store, Clock.fixed(now, ZoneOffset.UTC))

    private fun date(text: String) = LocalDate.parse(text)

    private fun index(secid: String, board: String, date: String, close: String) =
        DailyBar(secid, board, date(date), BigDecimal(close), QuoteUnit.POINTS, null)

    private fun ratio(to: String, from: String) =
        Ratio(BigDecimal(to).divide(BigDecimal(from), MathContext.DECIMAL128) - BigDecimal.ONE)

    @Test
    fun `indices in catalogue order with day change and freshness`() {
        store.bars.saveAll(
            listOf(
                index("IMOEX", "SNDX", "2026-10-29", "2496.26"),
                index("IMOEX", "SNDX", "2026-10-30", "2509.26"),
                index("MOEXFN", "SNDX", "2026-10-29", "10000"),
            ),
        )

        val indices = overview.snapshot().indices

        indices.map { it.series } shouldContainExactly MarketDataSync.INDICES
        val imoex = indices.single { it.series.secid == "IMOEX" }
        imoex.stats!!.dayChange shouldBe ratio("2509.26", "2496.26")
        imoex.freshness shouldBe Freshness.FRESH
        indices.single { it.series.secid == "MOEXFN" }.freshness shouldBe Freshness.STALE
        indices.single { it.series.secid == "RGBI" }.let {
            it.stats shouldBe null
            it.freshness shouldBe Freshness.NO_DATA
        }
    }

    @Test
    fun `key rate with actual stored date and the previous rate`() {
        store.keyRates.saveAll(
            listOf("2026-10-22", "2026-10-23").map { KeyRate(date(it), BigDecimal("16.5")) } +
                listOf("2026-10-26", "2026-10-27", "2026-10-30").map { KeyRate(date(it), BigDecimal("14")) },
        )

        overview.snapshot().keyRate shouldBe KeyRateView(
            BigDecimal("14"), date("2026-10-26"), BigDecimal("16.5"), asOf = date("2026-10-30"),
        )
    }

    @Test
    fun `an unchanged key rate retains actual stored date`() {
        store.keyRates.saveAll(listOf(KeyRate(date("2026-10-29"), BigDecimal("14")), KeyRate(date("2026-10-30"), BigDecimal("14"))))

        overview.snapshot().keyRate shouldBe KeyRateView(BigDecimal("14"), null, null, asOf = date("2026-10-30"))
    }

    @Test
    fun `future curve dates are excluded from market snapshot`() {
        store.gCurve.saveAll(
            listOf(
                GCurvePoint(date("2026-10-29"), BigDecimal("1"), BigDecimal("14")),
                GCurvePoint(date("2026-10-31"), BigDecimal("1"), BigDecimal("15")),
            ),
        )

        val snapshot = overview.snapshot()

        snapshot.curveDate shouldBe date("2026-10-29")
        snapshot.curve shouldContainExactly listOf(CurveTenor(BigDecimal("1"), BigDecimal("14"), null))
    }

    @Test
    fun `CBR rates of USD, CNY and EUR with change`() {
        store.fxRates.saveAll(
            listOf(
                OfficialFx(date("2026-10-29"), CurrencyCode.USD, BigDecimal("80.7")),
                OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761")),
                OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844")),
                OfficialFx(date("2026-10-30"), CurrencyCode("KZT"), BigDecimal("0.176499")),
            ),
        )

        overview.snapshot().fx shouldContainExactly listOf(
            FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761")), ratio("80.6761", "80.7")),
            FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844")), null),
        )
    }

    @Test
    fun `MOEX CNYRUB TOM is exposed separately from official CBR rates`() {
        store.bars.saveAll(listOf(
            DailyBar("CNYRUB_TOM", "CETS", date("2026-10-29"), BigDecimal("12.01"), QuoteUnit.CURRENCY, null),
            DailyBar("CNYRUB_TOM", "CETS", date("2026-10-30"), BigDecimal("12.08"), QuoteUnit.CURRENCY, null),
        ))

        overview.snapshot().exchangeCny shouldBe IndexQuote(
            MarketDataSync.CNY_RUB,
            InstrumentStats.of(store.bars.findRange("CNYRUB_TOM", "CETS", date("2026-10-29"), date("2026-10-30"))),
            Freshness.FRESH,
        )
    }

    @Test
    fun `market breadth is read from the latest stored TQBR observation`() {
        val value = ru.enzolu.invest.domain.market.MarketBreadth(
            date("2026-10-30"), advancers = 120, decliners = 80, unchanged = 35, tradedValue = BigDecimal("1234567890"),
        )
        breadth.save(value)

        overview.snapshot().breadth shouldBe value
    }

    @Test
    fun `commodity futures are read from latest stored observations`() {
        val value = CommodityFuture(CommodityFutureKind.BRENT, "BRF7", date("2027-01-04"), date("2026-10-30"),
            BigDecimal("90.9"), BigDecimal("90.6"))
        commodities.saveAll(listOf(value))

        overview.snapshot().commodities shouldContainExactly listOf(value)
    }

    @Test
    fun `G-curve tenors with change against the previous date`() {
        store.gCurve.saveAll(
            listOf("0.25" to "13.2776", "1" to "14.0602", "3" to "15.4191", "5" to "16.0512", "10" to "16.5553")
                .map { (tenor, value) -> GCurvePoint(date("2026-10-30"), BigDecimal(tenor), BigDecimal(value)) } +
                GCurvePoint(date("2026-10-29"), BigDecimal("1"), BigDecimal("14.1")),
        )

        val snapshot = overview.snapshot()

        snapshot.curveDate shouldBe date("2026-10-30")
        snapshot.curve shouldContainExactly listOf(
            CurveTenor(BigDecimal("1"), BigDecimal("14.0602"), Pp(BigDecimal("-0.0398"))),
            CurveTenor(BigDecimal("3"), BigDecimal("15.4191"), null),
            CurveTenor(BigDecimal("5"), BigDecimal("16.0512"), null),
            CurveTenor(BigDecimal("10"), BigDecimal("16.5553"), null),
        )
    }

    @Test
    fun `an empty store gives an overview without data`() {
        val snapshot = overview.snapshot()

        snapshot.takenAt shouldBe now
        snapshot.keyRate shouldBe null
        snapshot.fx shouldBe emptyList()
        snapshot.curveDate shouldBe null
        snapshot.curve shouldBe emptyList()
    }
}
