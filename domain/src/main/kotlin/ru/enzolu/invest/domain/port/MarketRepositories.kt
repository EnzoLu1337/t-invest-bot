package ru.enzolu.invest.domain.port

import java.time.LocalDate
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo

interface MarketBarRepository {
    fun saveAll(bars: List<DailyBar>)
    fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate): List<DailyBar>
    fun latestDate(secid: String, board: String): LocalDate?
}
interface KeyRateRepository {
    fun saveAll(rates: List<KeyRate>)
    fun findRange(from: LocalDate, to: LocalDate): List<KeyRate>
    fun latestDate(): LocalDate?
}
interface FxRateRepository {
    fun saveAll(rates: List<OfficialFx>)
    fun findRange(from: LocalDate, to: LocalDate): List<OfficialFx>
    fun latestDate(): LocalDate?
}
interface GCurveRepository {
    fun saveAll(points: List<GCurvePoint>)
    fun findOn(date: LocalDate): List<GCurvePoint>
    fun latestDates(limit: Int): List<LocalDate>
}
interface SecurityInfoRepository {
    fun upsert(info: SecurityInfo)
    fun findBySecids(secids: Collection<String>): List<SecurityInfo>
}
interface BondScheduleRepository {
    fun upsert(schedule: BondSchedule)
    fun findBySecids(secids: Collection<String>): List<BondSchedule>
}
interface MarketBreadthRepository {
    fun save(breadth: MarketBreadth)
    fun latest(): MarketBreadth?
}
interface CommodityFutureRepository {
    fun saveAll(rows: List<CommodityFuture>)
    fun findRange(kind: CommodityFutureKind, from: LocalDate, to: LocalDate): List<CommodityFuture>
    fun latest(): List<CommodityFuture>
}
