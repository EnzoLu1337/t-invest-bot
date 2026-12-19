package ru.enzolu.invest.storage.market

import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.market.MarketBreadth
import ru.enzolu.invest.domain.port.MarketBreadthRepository

@Repository
class JdbcMarketBreadthRepository(private val jdbc: JdbcClient) : MarketBreadthRepository {
    override fun save(breadth: MarketBreadth) {
        jdbc.sql("""
            insert into market_breadth (trading_date, advancers, decliners, unchanged, traded_value)
            values (:date, :advancers, :decliners, :unchanged, :tradedValue)
            on conflict (trading_date) do update set
                advancers = excluded.advancers, decliners = excluded.decliners,
                unchanged = excluded.unchanged, traded_value = excluded.traded_value
        """)
            .param("date", breadth.date)
            .param("advancers", breadth.advancers)
            .param("decliners", breadth.decliners)
            .param("unchanged", breadth.unchanged)
            .param("tradedValue", breadth.tradedValue)
            .update()
    }

    override fun latest(): MarketBreadth? = jdbc.sql("""
        select trading_date, advancers, decliners, unchanged, traded_value
        from market_breadth order by trading_date desc limit 1
    """).query(ROW).list().firstOrNull()

    private companion object {
        val ROW = RowMapper<MarketBreadth> { rs, _ ->
            MarketBreadth(
                rs.getObject("trading_date", java.time.LocalDate::class.java),
                rs.getInt("advancers"), rs.getInt("decliners"), rs.getInt("unchanged"),
                rs.getBigDecimal("traded_value"),
            )
        }
    }
}
