package ru.enzolu.invest.marketdata.moex

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BidWindow
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.OfzAuction

class MoexIssClientTest {
    private val base = "https://iss.test"
    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val clock = Clock.fixed(Instant.parse("2026-11-01T10:15:30.123456789Z"), ZoneOffset.UTC)
    private val client = MoexIssClient(builder, base, clock)

    @Test
    fun `commodity futures choose nearest unexpired BR GOLD and NG contracts and read close`() {
        val securities = "$base/iss/engines/futures/markets/forts/boards/RFUD/securities.json" +
            "?iss.meta=off&iss.only=securities&securities.columns=SECID,BOARDID,ASSETCODE,LASTTRADEDATE,PREVPRICE"
        expect(securities, """
            {"securities":{"columns":["SECID","BOARDID","ASSETCODE","LASTTRADEDATE","PREVPRICE"],"data":[
              ["BRF7","RFUD","BR","2027-01-04",90.61], ["BRG7","RFUD","BR","2027-02-01",88.38],
              ["GDH7","RFUD","GOLD","2027-03-19",3741.3], ["GDM7","RFUD","GOLD","2027-06-18",3821.5],
              ["NGZ6","RFUD","NG","2026-12-29",3.591], ["NGF7","RFUD","NG","2027-01-27",3.147]]}}
        """.trimIndent())
        fun history(secid: String, close: String, previous: String) {
            expect("$base/iss/history/engines/futures/markets/forts/boards/RFUD/securities/$secid.json" +
                "?iss.meta=off&iss.only=history,history.cursor&history.columns=TRADEDATE,CLOSE" +
                "&from=2026-11-28&till=2026-12-08&start=0", """
                {"history":{"columns":["TRADEDATE","CLOSE"],"data":[["2026-12-07",$previous],["2026-12-08",$close]]},
                 "history.cursor":{"columns":["INDEX","TOTAL","PAGESIZE"],"data":[[0,2,100]]}}
            """.trimIndent())
        }
        history("BRF7", "90.90", "90.61")
        history("GDH7", "3750.10", "3741.3")
        history("NGZ6", "3.600", "3.591")

        client.commodityFutures(date("2026-12-08")) shouldContainExactly listOf(
            CommodityFuture(CommodityFutureKind.BRENT, "BRF7", date("2027-01-04"), date("2026-12-08"), BigDecimal("90.9"), BigDecimal("90.61")),
            CommodityFuture(CommodityFutureKind.GOLD, "GDH7", date("2027-03-19"), date("2026-12-08"), BigDecimal("3750.1"), BigDecimal("3741.3")),
            CommodityFuture(CommodityFutureKind.NATURAL_GAS, "NGZ6", date("2026-12-29"), date("2026-12-08"), BigDecimal("3.6"), BigDecimal("3.591")),
        )
    }

    @Test
    fun `TQBR breadth counts valid close pairs and sums traded value`() {
        val url = "$base/iss/history/engines/stock/markets/shares/boards/TQBR/securities.json" +
            "?iss.meta=off&iss.only=history,history.cursor&history.columns=SECID,BOARDID,TRADEDATE,LEGALCLOSEPRICE,VALUE" +
            "&from=2026-11-24&till=2026-12-08&start=0"
        expect(url, """
            {"history":{"columns":["SECID","BOARDID","TRADEDATE","LEGALCLOSEPRICE","VALUE"],"data":[
              ["SBER","TQBR","2026-12-01",90,90],
              ["GAZP","TQBR","2026-12-01",90,20],
              ["LKOH","TQBR","2026-12-01",70,10],
              ["SBER","TQBR","2026-12-08",100,100],
              ["GAZP","TQBR","2026-12-08",80,20],
              ["LKOH","TQBR","2026-12-08",70,10]]},
             "history.cursor":{"columns":["INDEX","TOTAL","PAGESIZE"],"data":[[0,6,6]]}}
        """.trimIndent())

        client.breadth(date("2026-12-08")) shouldBe MarketBreadth(date("2026-12-08"), 1, 1, 1, BigDecimal("130"))
    }

    @Test
    fun `currency history uses the currency engine and CLOSE`() {
        val url = "$base/iss/history/engines/currency/markets/selt/boards/CETS/securities/CNYRUB_TOM.json" +
            "?iss.meta=off&iss.only=history,history.cursor&history.columns=TRADEDATE,CLOSE" +
            "&from=2026-10-28&till=2026-10-30&start=0"
        expect(url, """
            {"history":{"columns":["TRADEDATE","CLOSE"],"data":[
              ["2026-10-30",12.08]]},
             "history.cursor":{"columns":["INDEX","TOTAL","PAGESIZE"],"data":[[0,1,100]]}}
        """.trimIndent())

        client.history(MoexMarket.CURRENCY, "CETS", "CNYRUB_TOM", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar("CNYRUB_TOM", "CETS", date("2026-10-30"), BigDecimal("12.08"), QuoteUnit.CURRENCY, null),
        )
    }

    @Test
    fun `main session prices require session one and exact date board ticker and bounded legal close`() {
        val url = "$base/iss/history/engines/stock/markets/shares/boards/TQBR/securities/SBER.json" +
            "?iss.meta=off&iss.only=history&tradingsession=1&from=2026-12-08&till=2026-12-08" +
            "&history.columns=SECID,BOARDID,TRADEDATE,TRADINGSESSION,HIGH,LOW,LEGALCLOSEPRICE,NUMTRADES"
        val row = """["SBER","TQBR","2026-12-08",1,279.98,277.44,278.41,75651]"""
        val variants = listOf(row, row.replace(",1,", ",3,"), row.replace("SBER","SB"), row.replace("TQBR","TQTF"),
            row.replace("-08","-07"), row.replace("277.44","279.11"), row.replace("75651","0"), "$row,$row", "")
        variants.forEach { value -> expect(url, """
            {"history":{"columns":["SECID","BOARDID","TRADEDATE","TRADINGSESSION","HIGH","LOW","LEGALCLOSEPRICE","NUMTRADES"],
            "data":[$value]}}
        """.trimIndent()) }
        fun read() = client.mainSession("SBER", date("2026-12-08"))
        val result = requireNotNull(read())
        result.low shouldBe BigDecimal("277.44")
        result.high shouldBe BigDecimal("279.98")
        result.close shouldBe BigDecimal("278.41")
        repeat(variants.size - 1) { read() shouldBe null }
    }

    private fun indexPage(start: Int, code: String, day: String = "2026-12-16") {
        expect("$base/iss/statistics/engines/stock/markets/index/analytics/MOEXBMI.json" +
            "?iss.meta=off&date=2026-12-16&start=$start", """
            {"analytics":{"columns":["indexid","tradedate","ticker","secids"],"data":[["MOEXBMI","$day","$code","$code"]]},
             "analytics.cursor":{"columns":["INDEX","TOTAL","PAGESIZE"],"data":[[$start,2,1]]}}
        """.trimIndent())
    }

    @Test fun `MOEXBMI requires a complete pinned trading day`() {
        indexPage(0, "ABC")
        indexPage(1, "XYZ")
        client.constituents(date("2026-12-16")) shouldBe setOf("ABC", "XYZ")
    }

    @Test fun `index pagination cannot silently mix days or accept repeated listings`() {
        indexPage(0, "ABC")
        indexPage(1, "ABC")
        indexPage(0, "ABC")
        indexPage(1, "XYZ", "2026-12-15")
        repeat(2) { shouldThrow<MarketDataException> { client.constituents(date("2026-12-16")) } }
    }

    @AfterEach
    fun verify() = server.verify()

    private fun date(text: String) = LocalDate.parse(text)

    private fun expect(url: String, body: String) {
        server.expect(requestTo(url))
            .andExpect(method(HttpMethod.GET))
            .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body(body))
    }

    @Test
    fun `October notices bind collection windows to issue codes and never substitute acceptance times`() {
        val single = Headline(104876, "О проведении 07 октября 2026 года аукциона по размещению ОФЗ выпуска №26252RMFS",
            Instant.parse("2026-10-06T13:27:59Z"))
        val pair = Headline(105076,
            "О проведении 14 октября 2026 года аукциона по размещению ОФЗ выпуска №26245RMFS и выпуска №26251RMFS",
            Instant.parse("2026-10-13T13:11:39Z"))
        val json = checkNotNull(javaClass.getResource("/moex/ofz-104876.json")).readText()
        val url = "$base/iss/sitenews/104876.json?iss.meta=off"
        val invalid = listOf("12:31 - 12:30", "12:00 - 12:00", "24:00 - 12:30", "12:00 - 13:15", "не указано")
        expect(url, json)
        invalid.forEach { expect(url, json.replace("12:00 - 12:30", it)) }
        expect(url, json)
        val two = checkNotNull(javaClass.getResource("/moex/ofz-105076.json")).readText()
        val pairUrl = "$base/iss/sitenews/105076.json?iss.meta=off"
        expect(pairUrl, two)
        expect(pairUrl, two)
        val noon = BidWindow(LocalTime.NOON, LocalTime.of(12, 30))
        fun read() = client.ofzAuction(single, date("2026-10-07"), setOf("26252"))
        read() shouldBe OfzAuction(mapOf("26252" to noon))
        repeat(invalid.size) { read() shouldBe OfzAuction() }
        client.ofzAuction(single, date("2026-10-07"), setOf("26252", "26251")) shouldBe null
        client.ofzAuction(pair, date("2026-10-14"), setOf("26245", "26251")) shouldBe OfzAuction(mapOf(
            "26245" to BidWindow(LocalTime.of(14, 30), LocalTime.of(15, 0)), "26251" to noon,
        ))
        client.ofzAuction(pair, date("2026-10-14"), setOf("26245")) shouldBe null
    }

    @Test
    fun `auction notice reconciles issue sets and both placement date labels against real ISS tables`() {
        val reader = MoexIssClient(builder, base, Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC))
        fun prepare(id: Int, day: String, at: String, first: String, second: String): () -> Unit {
            val item = Headline(id, "О проведении $day декабря 2026 года аукционов по размещению ОФЗ " +
                "выпуска № ${first}RMFS и выпуска № ${second}RMFS", Instant.parse(at))
            val url = "$base/iss/sitenews/$id.json?iss.meta=off"
            val json = checkNotNull(javaClass.getResource("/moex/ofz-$id.json")).readText()
            val target = date("2026-12-$day")
            val issues = setOf(first, second)
            val bad = listOf(
                json.replaceFirst("Министерство финансов Российской Федерации", "Другой эмитент"),
                json.replaceFirst("SU$first", "SU99999"), json.replaceFirst("PACT", "TQOB"),
                json.replaceFirst(">${day.toInt()} декабря 2026 г.", ">1 декабря 2026 г."),
                json.replaceFirst("${first}RMFS от", "${second}RMFS от"),
                json.replaceFirst("О проведении", "Об отмене"),
            )
            expect(url, json)
            bad.forEach { expect(url, it) }
            return {
                val morning = if (id == 106566) "26218" else "29030"
                val afternoon = if (id == 106566) "52006" else "29032"
                reader.ofzAuction(item, target, issues) shouldBe OfzAuction(mapOf(
                    morning to BidWindow(LocalTime.NOON, LocalTime.of(12, 30)),
                    afternoon to BidWindow(LocalTime.of(14, 30), LocalTime.of(15, 0)),
                ))
                repeat(bad.size) { reader.ofzAuction(item, target, issues) shouldBe null }
            }
        }
        val floating = prepare(106814, "09", "2026-12-08T14:49:50Z", "29030", "29032")
        val mixed = prepare(106566, "02", "2026-12-01T15:46:15Z", "52006", "26218")
        floating()
        mixed()
    }

    @Test
    fun `article checks all identity fields and returns only visible text`() {
        val headline = Headline(107103, "Публикация", Instant.parse("2026-11-01T10:00:00Z"))
        val url = "$base/iss/sitenews/107103.json?iss.meta=off"
        fun body(id: Int = 107103, title: String = "Публикация", date: String = "2026-11-01 13:00:00") = """
            {"content":{"columns":["id","title","published_at","body"],"data":[
            [$id,"$title","$date","<script>unsafe</script><p>Факт &amp; <a href='https://invalid'>текст</a>.</p>"]
            ]}}
        """
        expect(url, body())
        expect(url, body(id = 8))
        expect(url, body(title = "Other"))
        expect(url, body(date = "2026-11-01 12:00:00"))
        client.article(headline)?.quote shouldBe "Факт & текст."
        repeat(3) { client.article(headline) shouldBe null }
    }

    @Test
    fun `public news uses no portfolio parameters and rejects invalid duplicate or future rows`() {
        expect("$base/iss/sitenews.json?iss.meta=off", """
            {"sitenews":{"columns":["title","published_at","id"],"data":[
              ["SBER","2026-11-01 13:15:30",107103],
              ["SBER","2026-11-01 13:15:30",107103],
              ["future","2026-11-01 13:15:31",9],
              ["invalid","2026-02-30 12:00:00",10],
              ["invalid","2026-11-01 12:00:00",-1]
            ]}}
        """)
        val feed = client.headlines()
        feed.partial shouldBe true
        feed.items.single().id shouldBe 107103
        feed.items.single().publishedAt shouldBe Instant.parse("2026-11-01T10:15:30Z")
    }

    private fun historyUrl(market: String, board: String, secid: String, columns: String, start: Int) =
        "$base/iss/history/engines/stock/markets/$market/boards/$board/securities/$secid.json" +
            "?iss.meta=off&iss.only=history,history.cursor&history.columns=$columns" +
            "&from=2026-10-28&till=2026-10-30&start=$start"

    @Test
    fun `index history reads CLOSE in points`() {
        expect(
            historyUrl("index", "SNDX", "IMOEX", "TRADEDATE,CLOSE,VALUE", 0),
            """
            {"history": {"columns": ["TRADEDATE", "CLOSE", "VALUE"], "data": [
              ["2026-10-28", 2522.93, 88502731758.42], ["2026-10-29", 2496.26, 73762327115.14],
              ["2026-10-30", 2509.26, 79437512352]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 3, 100]]}}
            """,
        )

        client.history(MoexMarket.INDEX, "SNDX", "IMOEX", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar("IMOEX", "SNDX", date("2026-10-28"), BigDecimal("2522.93"), QuoteUnit.POINTS, BigDecimal("88502731758.42")),
            DailyBar("IMOEX", "SNDX", date("2026-10-29"), BigDecimal("2496.26"), QuoteUnit.POINTS, BigDecimal("73762327115.14")),
            DailyBar("IMOEX", "SNDX", date("2026-10-30"), BigDecimal("2509.26"), QuoteUnit.POINTS, BigDecimal("79437512352")),
        )
    }

    @Test
    fun `bond history carries accrued interest, yield and duration`() {
        expect(
            historyUrl("bonds", "TQOB", "SU26233RMFS5", "TRADEDATE,LEGALCLOSEPRICE,VALUE,ACCINT,YIELDCLOSE,DURATION", 0),
            """
            {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE", "ACCINT", "YIELDCLOSE", "DURATION"], "data": [
              ["2026-10-30", 56.66, 390900837.49, 15.54, 15.81, 2188]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 1, 100]]}}
            """,
        )

        client.history(MoexMarket.BONDS, "TQOB", "SU26233RMFS5", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar(
                "SU26233RMFS5", "TQOB", date("2026-10-30"), BigDecimal("56.66"), QuoteUnit.PERCENT_OF_NOMINAL,
                BigDecimal("390900837.49"), BigDecimal("15.54"), BigDecimal("15.81"), 2188,
            ),
        )
    }

    @Test
    fun `share history follows the cursor and skips days without a close`() {
        val columns = "TRADEDATE,LEGALCLOSEPRICE,VALUE"
        expect(
            historyUrl("shares", "TQBR", "SBER", columns, 0),
            """
            {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE"], "data": [
              ["2026-10-28", 298.6, 7652910893.95], ["2026-10-29", null, 0]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 3, 2]]}}
            """,
        )
        expect(
            historyUrl("shares", "TQBR", "SBER", columns, 2),
            """
            {"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE"], "data": [
              ["2026-10-30", 296.4, 4416114588.63]]},
             "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[2, 3, 2]]}}
            """,
        )

        client.history(MoexMarket.SHARES, "TQBR", "SBER", date("2026-10-28"), date("2026-10-30")) shouldContainExactly listOf(
            DailyBar("SBER", "TQBR", date("2026-10-28"), BigDecimal("298.6"), QuoteUnit.CURRENCY, BigDecimal("7652910893.95")),
            DailyBar("SBER", "TQBR", date("2026-10-30"), BigDecimal("296.4"), QuoteUnit.CURRENCY, BigDecimal("4416114588.63")),
        )
    }

    @Test
    fun `G-curve reads year yields of the date`() {
        expect(
            "$base/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date=2026-10-30",
            """
            {"yearyields": {"columns": ["tradedate", "tradetime", "period", "value"], "data": [
              ["2026-10-30", "18:54:59", 0.25, 13.2776], ["2026-10-30", "18:54:59", 0.50, 13.5586],
              ["2026-10-30", "18:54:59", 10.00, 16.5553]]}}
            """,
        )

        client.gCurve(date("2026-10-30")) shouldContainExactly listOf(
            GCurvePoint(date("2026-10-30"), BigDecimal("0.25"), BigDecimal("13.2776")),
            GCurvePoint(date("2026-10-30"), BigDecimal("0.5"), BigDecimal("13.5586")),
            GCurvePoint(date("2026-10-30"), BigDecimal("10"), BigDecimal("16.5553")),
        )
    }

    @Test
    fun `G-curve keeps only the latest publication of the day and is empty on weekends`() {
        expect(
            "$base/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date=2026-10-30",
            """
            {"yearyields": {"columns": ["tradedate", "tradetime", "period", "value"], "data": [
              ["2026-10-30", "12:00:00", 1.00, 14.1], ["2026-10-30", "18:54:59", 1.00, 14.0602]]}}
            """,
        )
        expect(
            "$base/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date=2026-11-01",
            """{"yearyields": {"columns": ["tradedate", "tradetime", "period", "value"], "data": []}}""",
        )

        client.gCurve(date("2026-10-30")) shouldContainExactly
            listOf(GCurvePoint(date("2026-10-30"), BigDecimal("1"), BigDecimal("14.0602")))
        client.gCurve(date("2026-11-01")) shouldBe emptyList()
    }

    private fun bondizationUrl(secid: String) =
        "$base/iss/securities/$secid/bondization.json?iss.meta=off&iss.only=coupons,amortizations,offers&limit=unlimited" +
            "&coupons.columns=coupondate,recorddate,startdate,faceunit,value,valueprc" +
            "&amortizations.columns=amortdate,faceunit,value,data_source&offers.columns=offerdate,offertype,price"

    @Test
    fun `bond schedule of an amortizing floater`() {
        expect(
            bondizationUrl("RU000A10F397"),
            """
            {"coupons": {"columns": ["coupondate", "recorddate", "startdate", "faceunit", "value", "valueprc"], "data": [
              ["2026-11-06", "2026-11-05", "2026-10-06", "RUB", 13.59, 16.0000000000],
              ["2030-06-06", "2030-06-05", "2030-05-06", "RUB", null, 16.0000000000]]},
             "amortizations": {"columns": ["amortdate", "faceunit", "value", "data_source"], "data": [
              ["2027-07-06", "RUB", 225, "amortization"], ["2030-06-06", "RUB", 0, "amortization"]]},
             "offers": {"columns": ["offerdate", "offertype", "price"], "data": [
              ["2028-06-06", "Оферта", null]]}}
            """,
        )

        val schedule = client.bondSchedule("RU000A10F397")

        schedule.secid shouldBe "RU000A10F397"
        schedule.faceUnit shouldBe CurrencyCode.RUB
        schedule.coupons shouldContainExactly listOf(
            Coupon(date("2026-11-06"), date("2026-11-05"), date("2026-10-06"), BigDecimal("13.59"), BigDecimal("16")),
            Coupon(date("2030-06-06"), date("2030-06-05"), date("2030-05-06"), null, BigDecimal("16")),
        )
        schedule.amortizations shouldContainExactly listOf(
            Amortization(date("2027-07-06"), BigDecimal("225"), maturity = false),
            Amortization(date("2030-06-06"), BigDecimal("0"), maturity = false),
        )
        schedule.offers shouldContainExactly listOf(Offer(date("2028-06-06"), "Оферта", null))
        schedule.fetchedAt shouldBe Instant.parse("2026-11-01T10:15:30Z")
    }

    @Test
    fun `bond schedule maps SUR to RUB and marks the maturity redemption`() {
        expect(
            bondizationUrl("SU26233RMFS5"),
            """
            {"coupons": {"columns": ["coupondate", "recorddate", "startdate", "faceunit", "value", "valueprc"], "data": [
              ["2027-01-27", "2027-01-26", "2026-07-29", "SUR", 30.42, 6.1]]},
             "amortizations": {"columns": ["amortdate", "faceunit", "value", "data_source"], "data": [
              ["2035-07-18", "SUR", 1000, "maturity"]]},
             "offers": {"columns": ["offerdate", "offertype", "price"], "data": []}}
            """,
        )

        val schedule = client.bondSchedule("SU26233RMFS5")

        schedule.faceUnit shouldBe CurrencyCode.RUB
        schedule.amortizations shouldContainExactly listOf(Amortization(date("2035-07-18"), BigDecimal("1000"), maturity = true))
        schedule.offers shouldBe emptyList()
    }

    @Test
    fun `non advancing history cursor fails instead of repeating requests`() {
        expect(
            historyUrl("shares", "TQBR", "SBER", "TRADEDATE,LEGALCLOSEPRICE,VALUE", 0),
            """{"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE"], "data": []},
              "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 100, 0]]}}""",
        )

        shouldThrow<MarketDataException> {
            client.history(MoexMarket.SHARES, "TQBR", "SBER", date("2026-10-28"), date("2026-10-30"))
        }
    }

    @Test
    fun `history page rejects fewer rows than its cursor promises`() {
        expect(
            historyUrl("shares", "TQBR", "SBER", "TRADEDATE,LEGALCLOSEPRICE,VALUE", 0),
            """{"history": {"columns": ["TRADEDATE", "LEGALCLOSEPRICE", "VALUE"], "data": [
              ["2026-10-28", 298.6, 7652910893.95]]},
              "history.cursor": {"columns": ["INDEX", "TOTAL", "PAGESIZE"], "data": [[0, 2, 2]]}}""",
        )

        shouldThrow<MarketDataException> {
            client.history(MoexMarket.SHARES, "TQBR", "SBER", date("2026-10-28"), date("2026-10-30"))
        }
    }

    private fun descriptionUrl(secid: String) =
        "$base/iss/securities/$secid.json?iss.meta=off&iss.only=description&description.columns=name,value"

    @Test
    fun `security info reads the description pairs`() {
        expect(
            descriptionUrl("SU26233RMFS5"),
            """
            {"description": {"columns": ["name", "value"], "data": [
              ["SECID", "SU26233RMFS5"], ["NAME", "ОФЗ-ПД 26233 18/07/2035"], ["MATDATE", "2035-07-18"],
              ["HASDEFAULT", "0"], ["HASTECHNICALDEFAULT", "1"], ["FACEVALUE", "1000"],
              ["BOND_TYPE", "Облигация с фиксированным (известным) купоном"], ["BOND_SUBTYPE", "До погашения"],
              ["EMITTER_ID", "1228"]]}}
            """,
        )

        val info = client.securityInfo("SU26233RMFS5")!!

        info.secid shouldBe "SU26233RMFS5"
        info.emitterId shouldBe "1228"
        info.bondType shouldBe "Облигация с фиксированным (известным) купоном"
        info.bondSubtype shouldBe "До погашения"
        info.hasDefault shouldBe false
        info.hasTechnicalDefault shouldBe true
        info.fetchedAt shouldBe Instant.parse("2026-11-01T10:15:30Z")
    }

    @Test
    fun `unknown secid has no security info`() {
        expect(descriptionUrl("NOSUCH1"), """{"description": {"columns": ["name", "value"], "data": []}}""")
        client.securityInfo("NOSUCH1") shouldBe null
    }

    @Test
    fun `HTTP and parse failures become MarketDataException`() {
        server.expect(requestTo(historyUrl("shares", "TQBR", "SBER", "TRADEDATE,LEGALCLOSEPRICE,VALUE", 0)))
            .andRespond(withStatus(HttpStatus.BAD_GATEWAY))
        expect(descriptionUrl("SBER"), "<html>maintenance</html>")

        shouldThrow<MarketDataException> {
            client.history(MoexMarket.SHARES, "TQBR", "SBER", date("2026-10-28"), date("2026-10-30"))
        }.message shouldStartWith "MOEX ISS history of SBER failed: "
        shouldThrow<MarketDataException> { client.securityInfo("SBER") }.message shouldStartWith
            "MOEX ISS description of SBER failed: "
    }

    @Test
    fun `security info parses security type subtype and qualified flag`() {
        expect(
            descriptionUrl("RU000A10FZB2"),
            """
            {"description": {"columns": ["name", "value"], "data": [
              ["EMITTER_ID", "1228"], ["BOND_TYPE", "Облигация с ипотечным покрытием"],
              ["BOND_SUBTYPE", "До погашения"], ["TYPE", "exchange_bond"],
              ["SECSUBTYPE", "Облигации с ипотечным покрытием"], ["ISQUALIFIEDINVESTORS", "1"]]}}
            """.trimIndent(),
        )
        val info = client.securityInfo("RU000A10FZB2")!!
        info.securityType shouldBe "exchange_bond"
        info.secSubtype shouldBe "Облигации с ипотечным покрытием"
        info.qualifiedOnly shouldBe true
        info.bondType shouldBe "Облигация с ипотечным покрытием"
        info.bondSubtype shouldBe "До погашения"
    }

    private fun bondPage(start: Int, code: String, unit: String = "RUB", subtype: String = "До погашения") {
        expect("$base/iss/history/engines/stock/markets/bonds/boards/TQOB/securities.json" +
            "?iss.meta=off&iss.only=history,history.cursor&date=2026-12-16&start=$start", """
            {"history":{"columns":["BOARDID","TRADEDATE","SECID","VALUE","YIELDCLOSE","DURATION","MATDATE",
            "CURRENCYID","FACEUNIT","BONDTYPE","BONDSUBTYPE","COUPON_DETAILS","LEGALCLOSEPRICE","NUMTRADES",
            "CALLOPTIONDATE","PUTOPTIONDATE","OFFERDATE","BUYBACKDATE"],
            "data":[["TQOB","2026-12-16","$code",5000000,14.23,379,"2028-01-19","SUR","$unit",
            "Облигация с фиксированным (известным) купоном","$subtype","Фиксированный с известными купонами",94,30,null,null,null,null]]},
            "history.cursor":{"columns":["INDEX","TOTAL","PAGESIZE"],"data":[[$start,2,1]]}}
        """.trimIndent())
    }

    @Test fun `dated board checks nominal and yield horizon across pages`() {
        bondPage(0, "CNY", "CNY")
        bondPage(1, "SU26212RMFS9")
        bondPage(0, "CALL", subtype = "До оферты (call)")
        bondPage(1, "PUT", subtype = "До оферты (put)")
        val row = client.closes("TQOB", date("2026-12-16")).single()
        row.ticker shouldBe "SU26212RMFS9"
        row.yieldPercent shouldBe "14.23".toBigDecimal()
        row.durationDays shouldBe 379
        client.closes("TQOB", date("2026-12-16")).size shouldBe 0
    }

    @Test fun `duplicated or incomplete board cannot become a weekly result`() {
        bondPage(0, "SU26212RMFS9")
        bondPage(1, "SU26212RMFS9")
        shouldThrow<MarketDataException> { client.closes("TQOB", date("2026-12-16")) }
    }

    @Test fun `bond identity and default status must be known before using an issue rating`() {
        val url = "$base/iss/securities/SU26212RMFS9.json?iss.meta=off&iss.only=description&description.columns=name,value"
        val reply = """{"description":{"columns":["name","value"],"data":[["ISIN","RU000A0JTK38"],
            ["HASDEFAULT","0"],["HASTECHNICALDEFAULT","0"],["TYPE","ofz_bond"]]}}"""
        expect(url, reply)
        expect(url, reply.replace("HASDEFAULT", "OTHER"))
        expect(url, reply)
        client.listingInfo("SU26212RMFS9", "RU0000000011") shouldBe null
        client.listingInfo("SU26212RMFS9", "RU000A0JTK38") shouldBe null
        client.listingInfo("SU26212RMFS9", "RU000A0JTK38")?.securityType shouldBe "ofz_bond"
    }

    @Test fun `daily candidate data uses fixed public feeds and discards duplicate codes and inactive rows`() {
        val fields = "SECID,BOARDID,ISIN,STATUS,PREVDATE,PREVPRICE,LOTSIZE,LISTLEVEL,CURRENCYID"
        val path = "$base/iss/engines/stock/markets/"
        val query = "/securities.json?iss.meta=off&iss.only=securities&securities.columns=$fields"
        val columns = fields.split(",").joinToString(",") { "\"" + it + "\"" }
        val row = """["SBER","TQBR","RU0009029540","A","2026-12-16",276.58,10,1,"SUR"]"""
        val same = row.replace("SBER", "DUP")
        expect(path + "shares/boards/TQBR" + query, """
            {"securities":{"columns":[$columns],"data":[$row,$same,${same.replace("10,1","1,1")},
            ${row.replace("SBER","ABC").replace("\"A\"","\"N\"")}]}}
        """.trimIndent())
        expect(path + "bonds" + query + ",MATDATE,FACEUNIT", """
            {"securities":{"columns":[$columns,"MATDATE","FACEUNIT"],"data":[
            ["SU26212RMFS9","TQOB","RU000A0JTK38","A","2026-12-16",93.41,1,1,"SUR","2028-01-19","USD"]]}}
        """.trimIndent())
        val source = MoexCandidateBoard(builder, base)
        val share = source.rows(MoexMarket.SHARES).single()
        share.ticker shouldBe "SBER"
        share.price shouldBe "276.58".toBigDecimal()
        share.lot shouldBe 10
        val bond = source.rows(MoexMarket.BONDS).single()
        bond.faceUnit shouldBe "USD"
        bond.maturity shouldBe LocalDate.parse("2028-01-19")
    }

    @Test fun `daily source rejects an oversized page even with valid json`() {
        expect("$base/iss/engines/stock/markets/shares/boards/TQBR/securities.json?iss.meta=off&iss.only=securities" +
            "&securities.columns=SECID,BOARDID,ISIN,STATUS,PREVDATE,PREVPRICE,LOTSIZE,LISTLEVEL,CURRENCYID",
            " ".repeat(2_000_001) + """{"securities":{"columns":[],"data":[]}}""")
        shouldThrow<IllegalArgumentException> { MoexCandidateBoard(builder, base).rows(MoexMarket.SHARES) }
    }

    @Test fun `public news rejects oversized pages before parsing`() {
        expect("$base/iss/sitenews.json?iss.meta=off", " ".repeat(2_000_001) +
            """{"sitenews":{"columns":["id","title","published_at"],"data":[]}}""")
        shouldThrow<MarketDataException> { client.headlines() }
    }

    @Test fun `candidate excerpt keeps exact code beyond the first 300 characters and retains all identity checks`() {
        val headline = Headline(107250, "Публикация", Instant.parse("2026-11-01T10:00:00Z"))
        val prefix = "В соответствии с Методикой определения НКО НКЦ (АО) риск-параметров " +
            "фондового рынка и рынка депозитов ПАО Московская Биржа "
        val text = "17.12.2026, 15-20 (мск) изменены значения верхней границы ценового коридора (до 131.43) " +
            "и диапазона оценки рыночных рисков (до 1540.95 руб., эквивалентно ставке 50.0 %) " +
            "ценной бумаги RU000A0ZYFN3 (ДОМ.РФ Б10)"
        repeat(2) {
            expect("$base/iss/sitenews/107250.json?iss.meta=off", """
                {"content":{"columns":["id","title","published_at","body"],"data":[
                [107250,"Публикация","2026-11-01 13:00:00","<p>$prefix$text</p>"]]}}
            """)
        }
        client.candidateArticle(headline)?.quote shouldBe text
        client.candidateArticle(headline.copy(title = "Other")) shouldBe null
    }
    @Test
    fun `RTSI index history omits a pending session with null close`() {
        expect(
            historyUrl("index", "RTSI", "MCFTR", "TRADEDATE,CLOSE,VALUE", 0),
            """{"history":{"columns":["TRADEDATE","CLOSE","VALUE"],"data":[
                ["2026-10-29",101.55,null],["2026-10-30",null,null]]},
                "history.cursor":{"columns":["INDEX","TOTAL","PAGESIZE"],"data":[[0,2,100]]}}""",
        )
        client.history(MoexMarket.INDEX, "RTSI", "MCFTR", date("2026-10-28"), date("2026-10-30"))
            .map { it.date } shouldContainExactly listOf(date("2026-10-29"))
    }
}
