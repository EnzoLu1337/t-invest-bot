package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.market.MoexMarket
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo

/** MOEX ISS, read-only. Every failure is a [MarketDataException]. */
interface MoexPort {
    fun mainSession(secid: String, date: LocalDate): ru.enzolu.invest.domain.market.SessionPrices? = null
    fun history(market: MoexMarket, board: String, secid: String, from: LocalDate, till: LocalDate): List<DailyBar>
    fun gCurve(date: LocalDate): List<GCurvePoint>
    fun bondSchedule(secid: String): BondSchedule
    fun securityInfo(secid: String): SecurityInfo?
    fun breadth(date: LocalDate): MarketBreadth? = null
    fun commodityFutures(date: LocalDate): List<CommodityFuture> = emptyList()
}

/** Bank of Russia, read-only. Every failure is a [MarketDataException]. */
interface CbrPort {
    fun fxRates(date: LocalDate): List<OfficialFx>
    fun keyRates(from: LocalDate, till: LocalDate): List<KeyRate>
}

open class MarketDataException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
