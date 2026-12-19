package ru.enzolu.invest.digest.render

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.analytics.instrument.InstrumentStats
import ru.enzolu.invest.digest.analysis.CurveTenor
import ru.enzolu.invest.digest.analysis.Freshness
import ru.enzolu.invest.digest.analysis.FxQuote
import ru.enzolu.invest.digest.analysis.IndexQuote
import ru.enzolu.invest.digest.analysis.KeyRateView
import ru.enzolu.invest.digest.analysis.MarketSnapshot
import ru.enzolu.invest.digest.collect.MarketDataSync
import ru.enzolu.invest.digest.collect.MarketSeries
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Pp
import ru.enzolu.invest.domain.money.Ratio

class MarketRendererTest {

    /** `_` stands for the no-break space used as grouping separator. */
    private fun nb(text: String) = text.replace('_', ' ')

    private fun date(text: String) = LocalDate.parse(text)

    private fun stats(date: String, close: String, change: String) =
        InstrumentStats(date(date), BigDecimal(close), Ratio.ofPercent(change), null, null, null, null)

    private fun quote(secid: String, date: String, close: String, change: String, freshness: Freshness) =
        IndexQuote(MarketDataSync.INDICES.single { it.secid == secid }, stats(date, close, change), freshness)

    /** Every catalogue index; the ones not in [known] have no data. */
    private fun quotes(vararg known: IndexQuote): List<IndexQuote> =
        MarketDataSync.INDICES.map { series -> known.firstOrNull { it.series == series } ?: IndexQuote(series, null, Freshness.NO_DATA) }

    @Test
    fun `full overview`() {
        val snapshot = MarketSnapshot(
            takenAt = Instant.parse("2026-10-30T16:05:00Z"),
            indices = quotes(
                quote("IMOEX", "2026-10-30", "2509.26", "0.52", Freshness.FRESH),
                quote("MCFTR", "2026-10-30", "7244.19", "0.83", Freshness.FRESH),
                quote("RGBI", "2026-10-29", "115.4", "-0.12", Freshness.STALE),
                quote("MOEXFN", "2026-10-30", "10000", "0.3", Freshness.FRESH),
                quote("MOEXOG", "2026-10-29", "9000", "-0.1", Freshness.STALE),
            ),
            keyRate = KeyRateView(BigDecimal("14"), date("2026-10-26"), BigDecimal("16.5"), asOf = date("2026-10-30")),
            fx = listOf(
                FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.USD, BigDecimal("80.6761")), Ratio.ofPercent("-0.03")),
                FxQuote(OfficialFx(date("2026-10-30"), CurrencyCode.CNY, BigDecimal("12.0844")), null),
            ),
            exchangeCny = IndexQuote(
                MarketDataSync.CNY_RUB, stats("2026-10-30", "12.08", "0.6"), Freshness.FRESH,
            ),
            breadth = ru.enzolu.invest.domain.market.MarketBreadth(
                date("2026-10-30"), 120, 80, 35, BigDecimal("1234567890"),
            ),
            curveDate = date("2026-10-30"),
            curve = listOf(
                CurveTenor(BigDecimal("1"), BigDecimal("14.0602"), Pp(BigDecimal("-0.0398"))),
                CurveTenor(BigDecimal("3"), BigDecimal("15.4191"), null),
                CurveTenor(BigDecimal("5"), BigDecimal("16.0512"), null),
                CurveTenor(BigDecimal("10"), BigDecimal("16.5553"), null),
            ),
        )

        MarketRenderer().render(snapshot) shouldBe nb(
            """
            <b>Рынок</b> · 30.10.2026 19:05 МСК
            <b>Индексы</b> · закрытие основной сессии 30.10.2026
            • IMOEX 2_509,26 (+0,5 %)
            • MCFTR 7_244,19 (+0,8 %)
            • RGBI 115,40 (-0,1 %) · закрытие 29.10.2026
            • RGBITR нет данных
            Отраслевые: MOEXFN +0,3 % · MOEXOG -0,1 % (29.10.2026) · MOEXCH нет данных · MOEXEU нет данных · MOEXMM нет данных · MOEXCN нет данных · MOEXIT нет данных · MOEXRE нет данных
            <b>ЦБ</b>
            Ключевая ставка: 14 % с 26.10.2026 (было 16,5 %)
            USD 80,6761 ₽ (0,0 %) · CNY 12,0844 ₽ — курсы на 30.10.2026
            CNY/RUB TOM 12,0800 ₽ (+0,6 %)
            Ширина TQBR · рост 120 · падение 80 · без изменения 35 · оборот 1_234_567_890 ₽
            <b>Кривая ОФЗ</b> · 30.10.2026
            1 год 14,06 % (-0,04 п.п.) · 3 года 15,42 % · 5 лет 16,05 % · 10 лет 16,56 %
            """.trimIndent(),
        )
    }

    @Test
    fun `overview without data`() {
        val snapshot = MarketSnapshot(Instant.parse("2026-10-31T09:00:00Z"), quotes(), null, emptyList(), null, emptyList())

        MarketRenderer().render(snapshot) shouldBe """
            <b>Рынок</b> · 31.10.2026 12:00 МСК
            <b>Индексы</b> · закрытие основной сессии
            • IMOEX нет данных
            • MCFTR нет данных
            • RGBI нет данных
            • RGBITR нет данных
            Отраслевые: MOEXFN нет данных · MOEXOG нет данных · MOEXCH нет данных · MOEXEU нет данных · MOEXMM нет данных · MOEXCN нет данных · MOEXIT нет данных · MOEXRE нет данных
            <b>ЦБ</b>
            Ключевая ставка: нет данных
            Курсы ЦБ: нет данных
            Кривая ОФЗ: нет данных
        """.trimIndent()
    }

    @Test
    fun `commodity futures show close change and contract date`() {
        val snapshot = MarketSnapshot(
            Instant.parse("2026-10-30T16:05:00Z"), quotes(), null, emptyList(), null, emptyList(),
            commodities = listOf(
                CommodityFuture(CommodityFutureKind.BRENT, "BRF7", date("2027-01-04"), date("2026-10-30"), BigDecimal("90.9"), BigDecimal("90.6")),
                CommodityFuture(CommodityFutureKind.GOLD, "GDH7", date("2027-03-19"), date("2026-10-30"), BigDecimal("3750.1"), null),
            ),
        )

        MarketRenderer().render(snapshot) shouldContain nb("<b>Сырьё FORTS</b>\nBrent 90,90 (+0,3 %) · контракт до 04.01.2027 · Gold 3_750,10 · контракт до 19.03.2027")
    }

    @Test
    fun `market data text is escaped`() {
        val series = MarketSeries(MoexMarket.INDEX, "SNDX", "A<B&C>")
        val snapshot = MarketSnapshot(
            Instant.parse("2026-10-30T16:05:00Z"),
            listOf(IndexQuote(series, stats("2026-10-30", "100", "0.3"), Freshness.FRESH)),
            null,
            emptyList(),
            null,
            emptyList(),
        )

        MarketRenderer().render(snapshot) shouldContain "Отраслевые: A&lt;B&amp;C&gt; +0,3 %"
    }

    @Test
    fun `a tenor without a label shows its years`() {
        val snapshot = MarketSnapshot(
            Instant.parse("2026-10-30T16:05:00Z"),
            quotes(),
            null,
            emptyList(),
            date("2026-10-30"),
            listOf(CurveTenor(BigDecimal("1.5"), BigDecimal("14.5"), null)),
        )

        MarketRenderer().render(snapshot).lines().last() shouldBe "1,5 г. 14,50 %"
    }
}
