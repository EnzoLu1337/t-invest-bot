package ru.enzolu.invest.storage.market

import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.market.CommodityFuture
import ru.enzolu.invest.domain.market.CommodityFutureKind
import ru.enzolu.invest.domain.port.CommodityFutureRepository

@Repository
class JdbcCommodityFutureRepository(private val jdbc: JdbcClient) : CommodityFutureRepository {
    override fun saveAll(rows: List<CommodityFuture>) {
        rows.forEach { row ->
            jdbc.sql("""
                insert into market_commodity_future
                    (commodity, secid, contract_date, trading_date, close, previous_close)
                values (:commodity, :secid, :contractDate, :tradingDate, :close, :previousClose)
                on conflict (commodity, trading_date) do update set
                    secid = excluded.secid, contract_date = excluded.contract_date,
                    close = excluded.close, previous_close = excluded.previous_close
            """)
                .param("commodity", row.kind.name)
                .param("secid", row.secid)
                .param("contractDate", row.contractDate)
                .param("tradingDate", row.date)
                .param("close", row.close)
                .param("previousClose", row.previousClose)
                .update()
        }
    }

    override fun findRange(kind: CommodityFutureKind, from: java.time.LocalDate, to: java.time.LocalDate): List<CommodityFuture> = jdbc.sql("""
        select commodity, secid, contract_date, trading_date, close, previous_close
        from market_commodity_future
        where commodity = :commodity and trading_date between :from and :to
        order by trading_date
    """.trimIndent()).param("commodity", kind.name).param("from", from).param("to", to)
        .query(ROW).list()

    override fun latest(): List<CommodityFuture> = jdbc.sql("""
        select commodity, secid, contract_date, trading_date, close, previous_close
        from market_commodity_future row
        where trading_date = (
            select max(newer.trading_date) from market_commodity_future newer
            where newer.commodity = row.commodity
        )
        order by commodity
    """).query(ROW).list()

    private companion object {
        val ROW = RowMapper<CommodityFuture> { rs, _ ->
            CommodityFuture(
                CommodityFutureKind.valueOf(rs.getString("commodity")),
                rs.getString("secid"),
                rs.getObject("contract_date", java.time.LocalDate::class.java),
                rs.getObject("trading_date", java.time.LocalDate::class.java),
                rs.getBigDecimal("close"),
                rs.getBigDecimal("previous_close"),
            )
        }
    }
}
