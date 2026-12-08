package ru.enzolu.invest.marketdata.moex

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import org.springframework.web.client.RestClient
import ru.enzolu.invest.domain.market.Amortization
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.Coupon
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.Offer
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.MarketDataException
import ru.enzolu.invest.domain.port.MoexPort

/**
 * Read-only MOEX ISS client (public data, no credentials). The [builder] must carry a request factory with timeouts;
 * every failure, including an unexpected response shape, is a [MarketDataException].
 */
class MoexIssClient(builder: RestClient.Builder, baseUrl: String, private val clock: Clock) : MoexPort {

    private val rest = builder.baseUrl(baseUrl).build()

    override fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar> =
        call("history of $secid") {
            val closeColumn = if (market == MoexMarket.INDEX) "CLOSE" else "LEGALCLOSEPRICE"
            val bondColumns = if (market == MoexMarket.BONDS) ",ACCINT,YIELDCLOSE,DURATION" else ""
            val bars = mutableListOf<DailyBar>()
            var start = 0
            while (true) {
                val blocks = get(
                    "/iss/history/engines/stock/markets/{market}/boards/{board}/securities/{secid}.json" +
                        "?iss.meta=off&iss.only=history,history.cursor&history.columns=TRADEDATE,$closeColumn,VALUE$bondColumns" +
                        "&from={from}&till={till}&start={start}",
                    market.path, board, secid, from, till, start,
                )
                val history = blocks.getValue("history")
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
                            tradedValue = history.decimal(row, "VALUE"),
                            accruedInterest = if (bond) history.decimal(row, "ACCINT") else null,
                            yieldPercent = if (bond) history.decimal(row, "YIELDCLOSE") else null,
                            durationDays = if (bond) history.int(row, "DURATION") else null,
                        )
                    }
                }
                val cursor = blocks.getValue("history.cursor")
                val page = cursor.rows.single()
                val index = cursor.int(page, "INDEX")!!
                val pageSize = cursor.int(page, "PAGESIZE")!!
                val total = cursor.int(page, "TOTAL")!!
                require(index == start && pageSize > 0 && total >= 0) { "Invalid ISS history cursor" }
                val next = Math.addExact(index, pageSize)
                if (next >= total) break
                start = next
            }
            bars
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

    override fun securityInfo(secid: String): SecurityInfo? = call("description of $secid") {
        val description = get(
            "/iss/securities/{secid}.json?iss.meta=off&iss.only=description&description.columns=name,value",
            secid,
        ).getValue("description")
        val fields = description.rows.associate { description.string(it, "name")!! to description.string(it, "value") }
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
