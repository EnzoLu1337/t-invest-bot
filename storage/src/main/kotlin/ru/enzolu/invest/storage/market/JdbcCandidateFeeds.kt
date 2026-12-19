package ru.enzolu.invest.storage.market

import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit.MICROS
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.FinancialObservation
import ru.enzolu.invest.domain.port.ArticleSource
import ru.enzolu.invest.domain.port.CandidateExcerpt
import ru.enzolu.invest.domain.port.Publication
import ru.enzolu.invest.domain.port.CandidateFeeds
import ru.enzolu.invest.domain.port.CompanyFigures
import ru.enzolu.invest.domain.port.DailyHeadlines
import ru.enzolu.invest.domain.port.WeeklyFigures
import ru.enzolu.invest.domain.port.Headline
import ru.enzolu.invest.domain.port.NewsPage
import ru.enzolu.invest.domain.port.AssetFigures
import ru.enzolu.invest.domain.port.Ttm
import ru.enzolu.invest.domain.time.moscowDate

@Repository
class JdbcCandidateFeeds(private val jdbc: JdbcClient) : CandidateFeeds {
    @Serializable
    private data class News(val id: Int, val title: String, val published: String)

    @Serializable
    private data class Company(val uid: String, val ticker: String, val isin: String, val asset: String,
        val currency: String, val amounts: Map<Ttm, String>, val pe: String?, val dividendYield: String? = null)

    override fun save(excerpt: CandidateExcerpt): Boolean = with(excerpt) {
        jdbc.sql("""
            insert into candidate_excerpt (day, article_id, source, quote, fetched_at)
            values (:day, :id, :source, :quote, :at)
            on conflict (day, article_id, source) do nothing
        """.trimIndent()).param("day", publication.fetchedAt.moscowDate()).param("id", id)
            .param("source", source.name).param("quote", publication.quote)
            .param("at", Timestamp.from(publication.fetchedAt.truncatedTo(MICROS))).update() == 1
    }

    override fun excerpts(at: Instant): List<CandidateExcerpt> = jdbc.sql("""
        select article_id, source, quote, fetched_at from candidate_excerpt
        where day = :day and fetched_at <= :at order by article_id, source
    """.trimIndent()).param("day", at.moscowDate()).param("at", Timestamp.from(at.truncatedTo(MICROS)))
        .query { rs, _ ->
            CandidateExcerpt(rs.getInt(1), ArticleSource.valueOf(rs.getString(2)),
                Publication(rs.getString(3), rs.getTimestamp(4).toInstant()))
        }.list()

    override fun save(news: DailyHeadlines): Boolean {
        val items = news.page.items.map { News(it.id, it.title, it.publishedAt.toString()) }
        return insert("MOEX_NEWS", news.checkedAt.moscowDate(), news.checkedAt, Json.encodeToString(items), news.page.partial)
    }

    override fun save(companies: WeeklyFigures): Boolean {
        val rows = companies.rows.map { company ->
            with(company.figures) {
                Company(company.uid.value, company.ticker, company.isin, assetUid, currency.code,
                    amounts.mapValues { it.value.amount.toPlainString() }, pe?.toPlainString(), dividendYield?.toPlainString())
            }
        }
        return insert("TINVEST_TTM", FinancialObservation.weekOf(companies.checkedAt), companies.checkedAt,
            Json.encodeToString(rows), false)
    }

    override fun news(at: Instant) = find("MOEX_NEWS", at.moscowDate(), at) { time, payload, partial ->
        val items = Json.decodeFromString<List<News>>(payload).map { Headline(it.id, it.title, Instant.parse(it.published)) }
        DailyHeadlines(time, NewsPage(items, partial))
    }

    override fun figures(at: Instant) = find("TINVEST_TTM", FinancialObservation.weekOf(at), at) { time, payload, _ ->
        WeeklyFigures(time, Json.decodeFromString<List<Company>>(payload).map {
            val currency = CurrencyCode.of(it.currency)
            val amounts = it.amounts.mapValues { entry -> Money.of(entry.value, currency) }
            CompanyFigures(InstrumentUid(it.uid), it.ticker, it.isin,
                AssetFigures(it.asset, amounts, it.pe?.toBigDecimal(), it.dividendYield?.toBigDecimal()))
        })
    }

    private fun insert(kind: String, period: LocalDate, at: Instant, payload: String, partial: Boolean) =
        jdbc.sql("""
            insert into candidate_feed (kind, period_start, checked_at, payload, partial)
            values (:kind, :period, :at, cast(:payload as jsonb), :partial)
            on conflict (kind, period_start) do nothing
        """.trimIndent()).param("kind", kind).param("period", period)
            .param("at", Timestamp.from(at.truncatedTo(MICROS))).param("payload", payload).param("partial", partial)
            .update() == 1

    private fun <T : Any> find(kind: String, period: LocalDate, at: Instant, decode: (Instant, String, Boolean) -> T): T? =
        jdbc.sql("""
            select checked_at, payload, partial from candidate_feed
            where kind = :kind and period_start = :period and checked_at <= :at
        """.trimIndent()).param("kind", kind).param("period", period)
            .param("at", Timestamp.from(at.truncatedTo(MICROS))).query { rs, _ ->
                decode(rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getBoolean(3))
            }.optional().orElse(null)
}
