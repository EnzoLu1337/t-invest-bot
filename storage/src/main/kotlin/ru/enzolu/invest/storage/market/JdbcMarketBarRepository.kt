package ru.enzolu.invest.storage.market

import java.sql.Types
import java.time.LocalDate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.port.MarketBarRepository

@Repository
class JdbcMarketBarRepository(private val jdbc: JdbcClient) : MarketBarRepository {

    @Transactional
    override fun saveAll(bars: List<DailyBar>) {
        bars.forEach { bar ->
            jdbc.sql(
                """
                insert into market_bar
                    (secid, board, trading_date, close, unit, traded_value, accrued_interest, yield_percent, duration_days, main_low, main_high)
                values (:secid, :board, :date, :close, :unit, :tradedValue, :accrued, :yield, :duration, :low, :high)
                on conflict (secid, board, trading_date) do update set
                    close = excluded.close, unit = excluded.unit, traded_value = excluded.traded_value,
                    accrued_interest = excluded.accrued_interest, yield_percent = excluded.yield_percent,
                    duration_days = excluded.duration_days,
                    main_low = coalesce(excluded.main_low,
                        case when market_bar.close = excluded.close then market_bar.main_low end),
                    main_high = coalesce(excluded.main_high,
                        case when market_bar.close = excluded.close then market_bar.main_high end)
                """,
            )
                .param("secid", bar.secid)
                .param("board", bar.board)
                .param("date", bar.date)
                .param("close", bar.close)
                .param("unit", bar.unit.name)
                .param("tradedValue", bar.tradedValue, Types.NUMERIC)
                .param("accrued", bar.accruedInterest, Types.NUMERIC)
                .param("yield", bar.yieldPercent, Types.NUMERIC)
                .param("low", bar.main?.low, Types.NUMERIC)
                .param("high", bar.main?.high, Types.NUMERIC)
                .param("duration", bar.durationDays, Types.INTEGER)
                .update()
        }
    }

    override fun findRange(secid: String, board: String, from: LocalDate, to: LocalDate): List<DailyBar> =
        jdbc.sql(
            """
            select * from market_bar
            where secid = :secid and board = :board and trading_date between :from and :to
            order by trading_date
            """,
        )
            .param("secid", secid)
            .param("board", board)
            .param("from", from)
            .param("to", to)
            .query(BAR)
            .list()

    override fun latestDate(secid: String, board: String): LocalDate? =
        jdbc.sql("select trading_date from market_bar where secid = :secid and board = :board order by trading_date desc limit 1")
            .param("secid", secid)
            .param("board", board)
            .query(RowMapper { rs, _ -> rs.getObject("trading_date", LocalDate::class.java) })
            .list()
            .firstOrNull()

    private companion object {
        val BAR = RowMapper<DailyBar> { rs, _ ->
            DailyBar(
                secid = rs.getString("secid"),
                board = rs.getString("board"),
                date = rs.getObject("trading_date", LocalDate::class.java),
                close = rs.getBigDecimal("close").canonical(),
                unit = QuoteUnit.valueOf(rs.getString("unit")),
                tradedValue = rs.getBigDecimal("traded_value")?.canonical(),
                accruedInterest = rs.getBigDecimal("accrued_interest")?.canonical(),
                yieldPercent = rs.getBigDecimal("yield_percent")?.canonical(),
                main = rs.getBigDecimal("main_low")?.let {
                    ru.enzolu.invest.domain.market.SessionPrices(it.canonical(), rs.getBigDecimal("main_high").canonical(),
                        rs.getBigDecimal("close").canonical())
                },
                durationDays = rs.getObject("duration_days", Int::class.javaObjectType),
            )
        }
    }
}
