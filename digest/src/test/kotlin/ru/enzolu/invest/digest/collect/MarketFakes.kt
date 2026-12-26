package ru.enzolu.invest.digest.collect

import java.time.LocalDate
import ru.enzolu.invest.domain.market.BondSchedule
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.SecurityInfo
import ru.enzolu.invest.domain.port.BondScheduleRepository
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.KeyRateRepository
import ru.enzolu.invest.domain.port.MarketBarRepository
import ru.enzolu.invest.domain.port.MarketBreadthRepository
import ru.enzolu.invest.domain.port.CommodityFutureRepository
import ru.enzolu.invest.domain.port.SecurityInfoRepository

class InMemoryBars : MarketBarRepository {
    private val rows = mutableMapOf<Triple<String, String, LocalDate>, DailyBar>()

    override fun saveAll(bars: List<DailyBar>) {
        bars.forEach { rows[Triple(it.secid, it.board, it.date)] = it }
    }

    override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate) =
        rows.values.filter { it.secid == secid && it.board == board && it.date in from..to }.sortedBy { it.date }

    override fun latestDate(secid: String, board: String) =
        rows.values.filter { it.secid == secid && it.board == board }.maxOfOrNull { it.date }
}

class InMemoryKeyRates : KeyRateRepository {
    private val rows = sortedMapOf<LocalDate, KeyRate>()

    override fun saveAll(rates: List<KeyRate>) {
        rates.forEach { rows[it.date] = it }
    }

    override fun findRange(from: LocalDate, to: LocalDate) = rows.values.filter { it.date in from..to }

    override fun latestDate(): LocalDate? = rows.keys.lastOrNull()
}

class InMemoryFxRates : FxRateRepository {
    private val rows = mutableMapOf<Pair<LocalDate, String>, OfficialFx>()

    override fun saveAll(rates: List<OfficialFx>) {
        rates.forEach { rows[it.date to it.currency.code] = it }
    }

    override fun findRange(from: LocalDate, to: LocalDate) =
        rows.values.filter { it.date in from..to }.sortedWith(compareBy({ it.date }, { it.currency.code }))

    override fun latestDate() = rows.values.maxOfOrNull { it.date }
}

class InMemoryGCurve : GCurveRepository {
    private val rows = mutableMapOf<Pair<LocalDate, java.math.BigDecimal>, GCurvePoint>()

    override fun saveAll(points: List<GCurvePoint>) {
        points.forEach { rows[it.date to it.tenorYears] = it }
    }

    override fun findOn(date: LocalDate) = rows.values.filter { it.date == date }.sortedBy { it.tenorYears }

    override fun latestDates(limit: Int) = rows.values.map { it.date }.distinct().sortedDescending().take(limit)
}

class InMemorySecurityInfo : SecurityInfoRepository {
    private val rows = mutableMapOf<String, SecurityInfo>()

    override fun upsert(info: SecurityInfo) {
        rows[info.secid] = info
    }

    override fun findBySecids(secids: Collection<String>) = secids.mapNotNull { rows[it] }
}

class InMemoryBondSchedules : BondScheduleRepository {
    private val rows = mutableMapOf<String, BondSchedule>()

    override fun upsert(schedule: BondSchedule) {
        rows[schedule.secid] = schedule
    }

    override fun findBySecids(secids: Collection<String>) = secids.mapNotNull { rows[it] }
}

class InMemoryMarketBreadth : MarketBreadthRepository {
    private val rows = mutableMapOf<LocalDate, MarketBreadth>()

    override fun save(breadth: MarketBreadth) {
        rows[breadth.date] = breadth
    }

    override fun latest() = rows.values.maxByOrNull { it.date }
}

class InMemoryCommodityFutures : CommodityFutureRepository {
    private val rows = mutableMapOf<Pair<String, LocalDate>, CommodityFuture>()

    override fun saveAll(rows: List<CommodityFuture>) {
        rows.forEach { this.rows[it.kind.name to it.date] = it }
    }

    override fun findRange(kind: CommodityFutureKind, from: LocalDate, to: LocalDate) =
        rows.values.filter { it.kind == kind && it.date in from..to }.sortedBy { it.date }

    override fun latest(): List<CommodityFuture> {
        val latest = rows.keys.groupBy({ it.first }, { it.second }).mapValues { it.value.maxOrNull() }
        return rows.values.filter { it.date == latest[it.kind.name] }.sortedBy { it.kind.ordinal }
    }
}

fun inMemoryMarketStore(breadth: MarketBreadthRepository? = null, commodities: CommodityFutureRepository? = null) = MarketStore(
    InMemoryBars(), InMemoryKeyRates(), InMemoryFxRates(), InMemoryGCurve(), InMemorySecurityInfo(), InMemoryBondSchedules(), breadth, commodities,
)
