package ru.enzolu.invest.marketdata.moex

import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.BondBoard
import ru.enzolu.invest.domain.port.BondClose
import ru.enzolu.invest.domain.port.BroadMarketIndex
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.ListingDescriptions
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.NewsSource
import ru.enzolu.invest.domain.port.OfzAuction
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.time.MOSCOW

/**
 * Read-only MOEX ISS client (public data, no credentials). The [builder] must carry a request factory with timeouts;
 * every failure, including an unexpected response shape, is a [MarketDataException].
 */
class MoexIssClient(builder: RestClient.Builder, baseUrl: String, private val clock: Clock,
    newsBuilder: RestClient.Builder? = null) : MoexPort, NewsSource, BroadMarketIndex, BondBoard, ListingDescriptions {

    private val rest = builder.baseUrl(baseUrl).build()

    private val news = newsBuilder?.baseUrl(baseUrl)?.build() ?: rest

    override fun constituents(date: LocalDate): Set<String> = call("MOEXBMI") {
        val codes = linkedSetOf<String>()
        var total = 0
        do {
            val blocks = get("/iss/statistics/engines/stock/markets/index/analytics/MOEXBMI.json" +
                "?iss.meta=off&date={date}&start={start}", date, codes.size)
            val cursor = blocks.getValue("analytics.cursor")
            val page = cursor.rows.single()
            val size = requireNotNull(cursor.int(page, "PAGESIZE"))
            val count = requireNotNull(cursor.int(page, "TOTAL"))
            require(cursor.int(page, "INDEX") == codes.size && size > 0 && count in 1..200)
            require(total == 0 || count == total)
            total = count
            val table = blocks.getValue("analytics")
            require(table.rows.size == minOf(size, total - codes.size))
            for (row in table.rows) {
                val ticker = requireNotNull(table.string(row, "ticker"))
                require(table.string(row, "indexid") == "MOEXBMI" && table.date(row, "tradedate") == date)
                require(ticker.matches(Regex("[A-Z0-9]{1,16}")) && table.string(row, "secids") == ticker)
                require(codes.add(ticker))
            }
        } while (codes.size < total)
        codes
    }

    override fun headlines(): NewsPage = call("news") {
        val table = news.get().uri("/iss/sitenews.json?iss.meta=off").exchange { _, response ->
            require(response.statusCode.value() == 200)
            val bytes = response.body.readNBytes(2_000_001)
            require(bytes.size <= 2_000_000)
            IssTable.parse(bytes.decodeToString(throwOnInvalidSequence = true)).getValue("sitenews")
        }
        val fetched = now()
        val rows = table.rows.take(50).mapNotNull { row ->
            try {
                val id = requireNotNull(table.int(row, "id"))
                val title = requireNotNull(table.string(row, "title")).trim()
                val timestamp = requireNotNull(table.string(row, "published_at"))
                val published = LocalDateTime.parse(timestamp.replace(' ', 'T'))
                    .atZone(MOSCOW).toInstant()
                require(id > 0 && title.length in 1..300 && title.none { it.isISOControl() || it.category == CharCategory.FORMAT } && published <= fetched)
                Headline(id, title, published)
            } catch (_: RuntimeException) {
                null
            }
        }
        val distinct = rows.distinct()
        val unique = distinct.groupBy { it.id }.values.mapNotNull { it.singleOrNull() }
        NewsPage(unique.sortedByDescending { it.publishedAt }, rows.size != table.rows.size || unique.size != distinct.size)
    }

    override fun article(expected: Headline) = publication(expected, false)

    override fun candidateArticle(expected: Headline) = publication(expected, true)

    private fun publication(expected: Headline, candidate: Boolean): Publication? = call("publication") {
        val body = publicationBody(expected) ?: return@call null
        val text = body.text()
        if (text.isBlank() || text.any { it.isISOControl() || it.category == CharCategory.FORMAT }) return@call null
        if (candidate) return@call Publication.candidate(text, now())
        val prefix = text.take(300)
        val quote = if (text.length <= 300) text else prefix.substringBeforeLast(' ', "").trimEnd()
        if (quote.isEmpty()) null else Publication(quote, now())
    }

    override fun ofzAuction(expected: Headline, date: LocalDate, issues: Set<String>): OfzAuction? =
        call("OFZ notice") {
            val body = publicationBody(expected) ?: return@call null
            parseOfzTables(body, date, issues)
        }

    private fun publicationBody(expected: Headline): Element? {
        require(expected.id > 0)
        val table = news.get().uri("/iss/sitenews/{id}.json?iss.meta=off", expected.id)
            .exchange { _, response ->
                require(response.statusCode.is2xxSuccessful)
                val bytes = response.body.readNBytes(2_000_001)
                require(bytes.size <= 2_000_000)
                IssTable.parse(bytes.decodeToString(throwOnInvalidSequence = true)).getValue("content")
            }
        val row = table.rows.singleOrNull() ?: return null
        val timestamp = table.string(row, "published_at") ?: return null
        val published = LocalDateTime.parse(timestamp.replace(' ', 'T')).atZone(MOSCOW).toInstant()
        if (table.int(row, "id") != expected.id || table.string(row, "title")?.trim() != expected.title ||
            published != expected.publishedAt || published > now()) return null

        val body = Jsoup.parseBodyFragment(table.string(row, "body") ?: return null).body()
        body.select("script,style,noscript,template,iframe,svg,form,[hidden],[aria-hidden=true]").remove()
        return body
    }

    override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> =
        call("history of $secid") {
            val closeColumn = if (market == MoexMarket.INDEX || market == MoexMarket.CURRENCY) "CLOSE" else "LEGALCLOSEPRICE"
            val valueColumn = if (market == MoexMarket.CURRENCY) "" else ",VALUE"
            val bondColumns = if (market == MoexMarket.BONDS) ",ACCINT,YIELDCLOSE,DURATION" else ""
            val engine = if (market == MoexMarket.CURRENCY) "currency" else "stock"
            val marketPath = if (market == MoexMarket.CURRENCY) "selt" else market.path
            val bars = mutableListOf<DailyBar>()
            var start = 0
            while (true) {
                val blocks = get(
                    "/iss/history/engines/{engine}/markets/{market}/boards/{board}/securities/{secid}.json" +
                        "?iss.meta=off&iss.only=history,history.cursor&history.columns=TRADEDATE,$closeColumn$valueColumn$bondColumns" +
                        "&from={from}&till={till}&start={start}",
                    engine, marketPath, board, secid, from, till, start,
                )
                val history = blocks.getValue("history")
                val cursor = blocks.getValue("history.cursor")
                val page = cursor.rows.single()
                val index = cursor.int(page, "INDEX")!!
                val pageSize = cursor.int(page, "PAGESIZE")!!
                val total = cursor.int(page, "TOTAL")!!
                require(index == start && pageSize > 0 && total >= start) { "Invalid ISS history cursor" }
                require(history.rows.size == minOf(pageSize, total - start)) { "Invalid ISS history page size" }
                history.rows.forEach { row ->
                    val close = history.decimal(row, closeColumn)
                    if (close != null && close.signum() > 0) {
                        val bond = market == MoexMarket.BONDS
                        bars += DailyBar(
                            secid = secid,
                            board = board,
                            date = history.date(row, "TRADEDATE")!!,
                            close = close,
                            unit = market.unit,
                            tradedValue = valueColumn.takeIf { it.isNotEmpty() }?.let { history.decimal(row, "VALUE") },
                            accruedInterest = if (bond) history.decimal(row, "ACCINT") else null,
                            yieldPercent = if (bond) history.decimal(row, "YIELDCLOSE") else null,
                            durationDays = if (bond) history.int(row, "DURATION") else null,
                        )
                    }
                }
                val next = Math.addExact(index, pageSize)
                if (next >= total) break
                start = next
            }
            bars
        }

    override fun breadth(date: LocalDate): MarketBreadth? = call("TQBR breadth") {
        val columns = listOf("SECID", "BOARDID", "TRADEDATE", "LEGALCLOSEPRICE", "VALUE")
        data class Row(val ticker: String, val date: LocalDate, val close: BigDecimal?, val value: BigDecimal?)
        val observations = mutableListOf<Row>()
        val seen = mutableSetOf<Pair<String, LocalDate>>()
        val from = date.minusDays(BREADTH_LOOKBACK_DAYS)
        var start = 0
        var total = 0
        do {
            val blocks = get(
                "/iss/history/engines/stock/markets/shares/boards/TQBR/securities.json" +
                    "?iss.meta=off&iss.only=history,history.cursor&history.columns=${columns.joinToString(",")}" +
                    "&from={from}&till={date}&start={start}", from, date, start,
            )
            val history = blocks.getValue("history")
            val cursor = blocks.getValue("history.cursor")
            require(history.hasColumns(columns))
            val page = cursor.rows.single()
            val index = requireNotNull(cursor.int(page, "INDEX"))
            val pageSize = requireNotNull(cursor.int(page, "PAGESIZE"))
            val count = requireNotNull(cursor.int(page, "TOTAL"))
            if (count == 0) return@call null
            require(index == start && pageSize > 0 && count in 1..100_000)
            require(total == 0 || count == total)
            total = count
            require(history.rows.size == minOf(pageSize, total - start))
            with(history) {
                rows.forEach { row ->
                    val ticker = requireNotNull(string(row, "SECID"))
                    val tradeDate = requireNotNull(date(row, "TRADEDATE"))
                    require(ticker.matches(Regex("[A-Z0-9._-]{1,32}")) && string(row, "BOARDID") == "TQBR" &&
                        tradeDate <= date && seen.add(ticker to tradeDate))
                    val close = decimal(row, "LEGALCLOSEPRICE")
                    require(close == null || close.signum() > 0)
                    val value = decimal(row, "VALUE")
                    require(value == null || value.signum() >= 0)
                    observations += Row(ticker, tradeDate, close, value)
                }
            }
            val next = Math.addExact(index, pageSize)
            if (next >= total) break
            start = next
        } while (true)
        val current = observations.filter { it.date == date }
        val previousDate = observations.asSequence().map { it.date }.filter { it < date }.maxOrNull() ?: return@call null
        val previous = observations.filter { it.date == previousDate }.associateBy { it.ticker }
        var advancers = 0
        var decliners = 0
        var unchanged = 0
        var turnover = BigDecimal.ZERO
        var missingTurnover = false
        current.forEach { row ->
            val close = row.close ?: return@forEach
            val previousClose = previous[row.ticker]?.close ?: return@forEach
            when (close.compareTo(previousClose)) {
                1 -> advancers++
                -1 -> decliners++
                else -> unchanged++
            }
            if (row.value == null) missingTurnover = true else turnover += row.value
        }
        if (advancers + decliners + unchanged == 0) null
        else MarketBreadth(date, advancers, decliners, unchanged, turnover.takeUnless { missingTurnover })
    }

    override fun commodityFutures(date: LocalDate): List<CommodityFuture> = call("FORTS commodities") {
        val columns = listOf("SECID", "BOARDID", "ASSETCODE", "LASTTRADEDATE", "PREVPRICE")
        val table = get(
            "/iss/engines/futures/markets/forts/boards/RFUD/securities.json" +
                "?iss.meta=off&iss.only=securities&securities.columns=${columns.joinToString(",")}",
        ).getValue("securities")
        require(table.hasColumns(columns))
        val candidates = table.rows.mapNotNull { row ->
            val kind = CommodityFutureKind.entries.firstOrNull { it.assetCode == table.string(row, "ASSETCODE") } ?: return@mapNotNull null
            require(table.string(row, "BOARDID") == "RFUD")
            val secid = requireNotNull(table.string(row, "SECID"))
            require(secid.matches(Regex("[A-Z0-9._-]{1,32}")))
            val contractDate = requireNotNull(table.date(row, "LASTTRADEDATE"))
            if (contractDate < date) return@mapNotNull null
            kind to CommodityContract(secid, contractDate, table.decimal(row, "PREVPRICE")?.takeIf { it.signum() > 0 })
        }.groupBy({ it.first }, { it.second })
            .mapValues { (kind, rows) -> rows.minWith(compareBy<CommodityContract> { it.contractDate }.thenBy { it.secid }) }
        candidates.mapNotNull { (kind, contract) ->
            val close = futuresClose(contract.secid, date) ?: return@mapNotNull null
            CommodityFuture(kind, contract.secid, contract.contractDate, close.date, close.close,
                close.previousClose ?: contract.previousClose)
        }.sortedBy { it.kind.ordinal }
    }

    private fun futuresClose(secid: String, till: LocalDate): CommodityClose? {
        val columns = listOf("TRADEDATE", "CLOSE")
        val blocks = get(
            "/iss/history/engines/futures/markets/forts/boards/RFUD/securities/{secid}.json" +
                "?iss.meta=off&iss.only=history,history.cursor&history.columns=${columns.joinToString(",")}" +
                "&from={from}&till={till}&start=0", secid, till.minusDays(COMMODITY_LOOKBACK_DAYS), till,
        )
        val history = blocks.getValue("history")
        val cursor = blocks.getValue("history.cursor")
        require(history.hasColumns(columns))
        val page = cursor.rows.single()
        val index = requireNotNull(cursor.int(page, "INDEX"))
        val pageSize = requireNotNull(cursor.int(page, "PAGESIZE"))
        val total = requireNotNull(cursor.int(page, "TOTAL"))
        require(index == 0 && pageSize > 0 && total >= 0 && history.rows.size == minOf(pageSize, total))
        val rows = history.rows.mapNotNull { row ->
            val tradeDate = history.date(row, "TRADEDATE") ?: return@mapNotNull null
            val close = history.decimal(row, "CLOSE")?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
            tradeDate to close
        }.filter { it.first <= till }.sortedBy { it.first }
        val last = rows.lastOrNull() ?: return null
        return CommodityClose(last.first, last.second, rows.getOrNull(rows.lastIndex - 1)?.second)
    }

    private data class CommodityContract(val secid: String, val contractDate: LocalDate, val previousClose: BigDecimal?)
    private data class CommodityClose(val date: LocalDate, val close: BigDecimal, val previousClose: BigDecimal?)

    private companion object {
        const val COMMODITY_LOOKBACK_DAYS = 10L
        const val BREADTH_LOOKBACK_DAYS = 14L
    }

    override fun mainSession(secid: String, date: LocalDate): ru.enzolu.invest.domain.market.SessionPrices? =
        call("TQBR main session") {
            val table = get("/iss/history/engines/stock/markets/shares/boards/TQBR/securities/{secid}.json" +
                "?iss.meta=off&iss.only=history&tradingsession=1&from={from}&till={till}" +
                "&history.columns=SECID,BOARDID,TRADEDATE,TRADINGSESSION,HIGH,LOW,LEGALCLOSEPRICE,NUMTRADES",
                secid, date, date).getValue("history")
            val row = table.rows.singleOrNull() ?: return@call null
            with(table) {
                if (string(row, "SECID") != secid || string(row, "BOARDID") != "TQBR" ||
                    date(row, "TRADEDATE") != date || int(row, "TRADINGSESSION") != 1 ||
                    (int(row, "NUMTRADES") ?: 0) <= 0) return@call null
                val low = decimal(row, "LOW") ?: return@call null
                val high = decimal(row, "HIGH") ?: return@call null
                val close = decimal(row, "LEGALCLOSEPRICE") ?: return@call null
                if (low.signum() <= 0 || close !in low..high) return@call null
                ru.enzolu.invest.domain.market.SessionPrices(low, high, close)
            }
        }

    override fun closes(board: String, date: LocalDate): List<BondClose> = call("bond board") {
        require(board == "TQOB" || board == "TQCB")
        val seen = mutableSetOf<String>()
        val result = mutableListOf<BondClose>()
        var total = 0
        do {
            val blocks = get("/iss/history/engines/stock/markets/bonds/boards/{board}/securities.json" +
                "?iss.meta=off&iss.only=history,history.cursor&date={date}&start={start}", board, date, seen.size)
            val cursor = blocks.getValue("history.cursor")
            val page = cursor.rows.single()
            val size = requireNotNull(cursor.int(page, "PAGESIZE"))
            val count = requireNotNull(cursor.int(page, "TOTAL"))
            require(cursor.int(page, "INDEX") == seen.size && size > 0 && count in 1..5000)
            require(total == 0 || count == total)
            total = count
            val table = blocks.getValue("history")
            require(table.rows.size == minOf(size, total - seen.size))
            with(table) {
                for (row in rows) {
                    require(string(row, "BOARDID") == board && date(row, "TRADEDATE") == date)
                    val ticker = requireNotNull(string(row, "SECID"))
                    require(ticker.isNotBlank() && seen.add(ticker))
                    if (string(row, "FACEUNIT") !in setOf("RUB", "SUR") || string(row, "CURRENCYID") !in setOf("RUB", "SUR") ||
                        string(row, "BONDTYPE") != "Облигация с фиксированным (известным) купоном" ||
                        string(row, "BONDSUBTYPE") != "До погашения" ||
                        string(row, "COUPON_DETAILS") != "Фиксированный с известными купонами" ||
                        listOf("CALLOPTIONDATE", "PUTOPTIONDATE", "OFFERDATE", "BUYBACKDATE").any { date(row, it) != null } ||
                        decimal(row, "LEGALCLOSEPRICE")?.signum() != 1 || (int(row, "NUMTRADES") ?: 0) <= 0) continue
                    val maturity = date(row, "MATDATE") ?: continue
                    val yield = decimal(row, "YIELDCLOSE") ?: continue
                    val duration = int(row, "DURATION") ?: continue
                    val value = decimal(row, "VALUE") ?: continue
                    if (yield.signum() > 0 && duration > 0 && value.signum() > 0 && date.plusDays(duration.toLong()) <= maturity)
                        result.add(BondClose(ticker, maturity, yield, duration, value))
                }
            }
        } while (seen.size < total)
        result
    }

    override fun gCurve(date: LocalDate): List<GCurvePoint> = call("G-curve on $date") {
        val yields = get("/iss/engines/stock/zcyc.json?iss.meta=off&iss.only=yearyields&date={date}", date).getValue("yearyields")
        val latest = yields.rows.maxOfOrNull { yields.string(it, "tradetime")!! }
        yields.rows
            .filter { yields.string(it, "tradetime") == latest }
            .map { GCurvePoint(yields.date(it, "tradedate")!!, yields.decimal(it, "period")!!, yields.decimal(it, "value")!!) }
    }

    override fun bondSchedule(secid: String): BondSchedule = call("bond schedule of $secid") {
        val blocks = get(
            "/iss/securities/{secid}/bondization.json?iss.meta=off&iss.only=coupons,amortizations,offers&limit=unlimited" +
                "&coupons.columns=coupondate,recorddate,startdate,faceunit,value,valueprc" +
                "&amortizations.columns=amortdate,faceunit,value,data_source&offers.columns=offerdate,offertype,price",
            secid,
        )
        val coupons = blocks.getValue("coupons")
        val amortizations = blocks.getValue("amortizations")
        val offers = blocks.getValue("offers")
        val faceUnit = coupons.rows.firstNotNullOfOrNull { coupons.string(it, "faceunit") }
            ?: amortizations.rows.firstNotNullOfOrNull { amortizations.string(it, "faceunit") }
            ?: throw MarketDataException("MOEX ISS has no bond schedule for $secid")
        BondSchedule(
            secid = secid,
            faceUnit = if (faceUnit == "SUR") CurrencyCode.RUB else CurrencyCode.of(faceUnit),
            coupons = coupons.rows.mapNotNull { row ->
                coupons.date(row, "coupondate")?.let { date ->
                    Coupon(
                        date = date,
                        recordDate = coupons.date(row, "recorddate"),
                        startDate = coupons.date(row, "startdate"),
                        value = coupons.decimal(row, "value"),
                        ratePercent = coupons.decimal(row, "valueprc"),
                    )
                }
            },
            amortizations = amortizations.rows.mapNotNull { row ->
                val date = amortizations.date(row, "amortdate")
                val value = amortizations.decimal(row, "value")
                if (date == null || value == null) {
                    null
                } else {
                    Amortization(date, value, maturity = amortizations.string(row, "data_source") == "maturity")
                }
            },
            offers = offers.rows.mapNotNull { row ->
                offers.date(row, "offerdate")?.let { Offer(it, offers.string(row, "offertype"), offers.decimal(row, "price")) }
            },
            fetchedAt = now(),
        )
    }

    override fun securityInfo(secid: String): SecurityInfo? = description(secid, null)

    override fun listingInfo(ticker: String, isin: String): SecurityInfo? = description(ticker, isin)

    private fun description(secid: String, isin: String?): SecurityInfo? = call("description of $secid") {
        val description = get(
            "/iss/securities/{secid}.json?iss.meta=off&iss.only=description&description.columns=name,value",
            secid,
        ).getValue("description")
        val fields = description.rows.associate { description.string(it, "name")!! to description.string(it, "value") }
        if (isin != null && (fields["ISIN"] != isin || fields["HASDEFAULT"] != "0" ||
                fields["HASTECHNICALDEFAULT"] != "0" || fields.size != description.rows.size)) return@call null
        if (fields.isEmpty()) {
            null
        } else {
            SecurityInfo(
                secid = secid,
                emitterId = fields["EMITTER_ID"],
                bondType = fields["BOND_TYPE"],
                bondSubtype = fields["BOND_SUBTYPE"],
                hasDefault = fields["HASDEFAULT"] == "1",
                hasTechnicalDefault = fields["HASTECHNICALDEFAULT"] == "1",
                fetchedAt = now(),
                securityType = fields["TYPE"],
                secSubtype = fields["SECSUBTYPE"],
                qualifiedOnly = when (fields["ISQUALIFIEDINVESTORS"]) {
                    "0" -> false
                    "1" -> true
                    else -> null
                },
            )
        }
    }

    private fun get(uri: String, vararg variables: Any): Map<String, IssTable> {
        val body = rest.get().uri(uri, *variables).retrieve().body(String::class.java)
            ?: throw MarketDataException("MOEX ISS returned an empty body")
        return IssTable.parse(body)
    }

    /** `timestamptz` keeps microseconds; whole seconds keep stored and fetched values equal. */
    private fun now(): Instant = clock.instant().truncatedTo(ChronoUnit.SECONDS)

    private fun <T> call(what: String, block: () -> T): T = try {
        block()
    } catch (e: RuntimeException) {
        throw MarketDataException("MOEX ISS $what failed: ${e.message}", e)
    }
}
