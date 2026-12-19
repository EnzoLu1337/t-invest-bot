package ru.enzolu.invest.storage.market

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import java.time.temporal.ChronoUnit.MICROS
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.FundamentalSample
import ru.enzolu.invest.domain.port.FundamentalsHistory
import ru.enzolu.invest.domain.port.Ttm

@Repository
class JdbcFundamentalsHistory(private val jdbc: JdbcClient) : FundamentalsHistory {
    override fun append(sample: FundamentalSample): Boolean {
        val data = sample.figures
        val insert = jdbc.sql("""
            insert into fundamentals (instrument_uid, asset_uid, week_start, checked_at, currency,
                revenue, profit, ebitda, fcf, pe, dividend_yield)
            values (:uid, :asset, :week, :at, :currency, :revenue, :profit, :ebitda, :fcf, :pe, :dividendYield)
            on conflict (instrument_uid, week_start) do nothing
        """.trimIndent()).param("uid", sample.uid.value).param("asset", data.assetUid).param("week", sample.week)
            .param("at", sample.checkedAt.truncatedTo(MICROS).atOffset(UTC))
            .param("currency", data.currency.code).param("pe", data.pe).param("dividendYield", data.dividendYield)
        for (metric in Ttm.entries) insert.param(metric.name.lowercase(), data.amounts[metric]?.amount)
        return insert.update() == 1
    }

    override fun recent(uids: Set<InstrumentUid>, at: Instant): Map<InstrumentUid, List<FundamentalSample>> {
        if (uids.isEmpty()) return emptyMap()
        return jdbc.sql("""
            select * from (
                select *, row_number() over (partition by instrument_uid order by week_start desc) as position
                from fundamentals where instrument_uid in (:uids) and checked_at <= :at
            ) ranked where position <= 2 order by instrument_uid, position
        """.trimIndent()).param("uids", uids.map { it.value }).param("at", at.truncatedTo(MICROS).atOffset(UTC))
            .query { rs, _ ->
                val currency = CurrencyCode.of(rs.getString("currency"))
                val amounts = Ttm.entries.mapNotNull { metric ->
                    rs.getBigDecimal(metric.name.lowercase())?.let { metric to Money(it, currency) }
                }.toMap()
                FundamentalSample(InstrumentUid(rs.getString("instrument_uid")),
                    rs.getObject("checked_at", OffsetDateTime::class.java).toInstant(),
                    AssetFigures(rs.getString("asset_uid"), amounts, rs.getBigDecimal("pe"),
                        rs.getBigDecimal("dividend_yield")))
            }.list().groupBy { it.uid }
    }
}
