package ru.enzolu.invest.storage.market

import java.time.LocalDate
import org.springframework.jdbc.core.RowMapper
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.market.GCurvePoint
import ru.enzolu.invest.domain.market.KeyRate
import ru.enzolu.invest.domain.market.OfficialFx
import ru.enzolu.invest.domain.market.canonical
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.port.FxRateRepository
import ru.enzolu.invest.domain.port.GCurveRepository
import ru.enzolu.invest.domain.port.KeyRateRepository

private val DATE = RowMapper { rs, _ -> rs.getObject(1, LocalDate::class.java) }

@Repository
class JdbcKeyRateRepository(private val jdbc: JdbcClient) : KeyRateRepository {

    @Transactional
    override fun saveAll(rates: List<KeyRate>) {
        rates.forEach {
            jdbc.sql(
                """
                insert into key_rate (rate_date, percent) values (:date, :percent)
                on conflict (rate_date) do update set percent = excluded.percent
                """,
            ).param("date", it.date).param("percent", it.percent).update()
        }
    }

    override fun findRange(from: LocalDate, to: LocalDate): List<KeyRate> =
        jdbc.sql("select rate_date, percent from key_rate where rate_date between :from and :to order by rate_date")
            .param("from", from)
            .param("to", to)
            .query(RowMapper { rs, _ -> KeyRate(rs.getObject("rate_date", LocalDate::class.java), rs.getBigDecimal("percent").canonical()) })
            .list()

    override fun latestDate(): LocalDate? =
        jdbc.sql("select rate_date from key_rate order by rate_date desc limit 1").query(DATE).list().firstOrNull()
}

@Repository
class JdbcFxRateRepository(private val jdbc: JdbcClient) : FxRateRepository {

    @Transactional
    override fun saveAll(rates: List<OfficialFx>) {
        rates.forEach {
            jdbc.sql(
                """
                insert into official_fx_rate (rate_date, currency, rub_per_unit) values (:date, :currency, :rate)
                on conflict (rate_date, currency) do update set rub_per_unit = excluded.rub_per_unit
                """,
            ).param("date", it.date).param("currency", it.currency.code).param("rate", it.rubPerUnit).update()
        }
    }

    override fun findRange(from: LocalDate, to: LocalDate): List<OfficialFx> =
        jdbc.sql(
            """
            select rate_date, currency, rub_per_unit from official_fx_rate
            where rate_date between :from and :to order by rate_date, currency
            """,
        )
            .param("from", from)
            .param("to", to)
            .query(
                RowMapper { rs, _ ->
                    OfficialFx(
                        rs.getObject("rate_date", LocalDate::class.java),
                        CurrencyCode(rs.getString("currency")),
                        rs.getBigDecimal("rub_per_unit").canonical(),
                    )
                },
            )
            .list()

    override fun latestDate(): LocalDate? =
        jdbc.sql("select rate_date from official_fx_rate order by rate_date desc limit 1").query(DATE).list().firstOrNull()
}

@Repository
class JdbcGCurveRepository(private val jdbc: JdbcClient) : GCurveRepository {

    @Transactional
    override fun saveAll(points: List<GCurvePoint>) {
        points.forEach {
            jdbc.sql(
                """
                insert into g_curve_point (trading_date, tenor_years, yield_percent) values (:date, :tenor, :yield)
                on conflict (trading_date, tenor_years) do update set yield_percent = excluded.yield_percent
                """,
            ).param("date", it.date).param("tenor", it.tenorYears).param("yield", it.yieldPercent).update()
        }
    }

    override fun findOn(date: LocalDate): List<GCurvePoint> =
        jdbc.sql("select trading_date, tenor_years, yield_percent from g_curve_point where trading_date = :date order by tenor_years")
            .param("date", date)
            .query(
                RowMapper { rs, _ ->
                    GCurvePoint(
                        rs.getObject("trading_date", LocalDate::class.java),
                        rs.getBigDecimal("tenor_years").canonical(),
                        rs.getBigDecimal("yield_percent").canonical(),
                    )
                },
            )
            .list()

    override fun latestDates(limit: Int): List<LocalDate> =
        jdbc.sql("select distinct trading_date from g_curve_point order by trading_date desc limit :limit")
            .param("limit", limit)
            .query(DATE)
            .list()
}
