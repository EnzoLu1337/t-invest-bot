package ru.enzolu.invest.storage.market

import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import java.time.temporal.ChronoUnit.MICROS
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.IssueRatingRepository
import ru.enzolu.invest.domain.port.IssueRatingHistory
import ru.enzolu.invest.domain.port.RatingStage

@Repository
class JdbcIssueRatingRepository(private val jdbc: JdbcClient) : IssueRatingRepository, IssueRatingHistory {
    override fun reserveAgencyQuery(weekStart: LocalDate): Boolean = jdbc.sql("""
        insert into profile_research_budget (week_start, queries) values (:week, 1)
        on conflict (week_start) do update set queries = profile_research_budget.queries + 1
        where profile_research_budget.queries < 10
    """.trimIndent()).param("week", weekStart).update() == 1

    override fun append(check: RatingCheck) {
        val payload = check.rows?.map {
            Row(it.agency, it.grade, it.published.toString(), it.objectType, it.action, it.releaseUrl, it.confirmedAt?.truncatedTo(MICROS)?.toString())
        }
        jdbc.sql("""
            insert into issue_rating_check (isin, checked_at, observations, check_stage)
            values (:isin, :at, cast(:rows as jsonb), :stage)
        """.trimIndent()).param("stage", check.stage?.name, Types.VARCHAR)
            .param("isin", check.isin).param("at", check.checkedAt.truncatedTo(MICROS).atOffset(UTC))
            .param("rows", payload?.let { Json.encodeToString(it) }, Types.VARCHAR).update()
    }

    override fun latest(isins: Set<String>, asOf: Instant) =
        observations(isins, asOf, 1).associateBy { it.isin }

    override fun lastSuccessfulAt(isins: Set<String>, asOf: Instant): Map<String, Instant> {
        if (isins.isEmpty()) return emptyMap()
        return jdbc.sql("""
            select isin, max(checked_at) as latest_success
            from issue_rating_check
            where isin in (:isins) and checked_at <= :at and observations is not null
            group by isin
        """.trimIndent()).param("isins", isins).param("at", asOf.truncatedTo(MICROS).atOffset(UTC))
            .query { rs, _ -> rs.getString("isin") to rs.getObject("latest_success", OffsetDateTime::class.java).toInstant() }
            .list().toMap()
    }

    override fun recent(isins: Set<String>, asOf: Instant) =
        observations(isins, asOf, 4).groupBy { it.isin }

    private fun observations(isins: Set<String>, asOf: Instant, limit: Int): List<RatingCheck> {
        if (isins.isEmpty()) return emptyList()
        return jdbc.sql("""
            select isin, checked_at, observations, check_stage from (
                select isin, checked_at, observations, check_stage,
                       row_number() over (partition by isin order by checked_at desc) as position
                from issue_rating_check where isin in (:isins) and checked_at <= :at
            ) ranked where position <= :limit order by isin, checked_at desc
        """.trimIndent()).param("isins", isins).param("at", asOf.truncatedTo(MICROS).atOffset(UTC)).param("limit", limit)
            .query { rs, _ ->
                val rows = rs.getString("observations")?.let { Json.decodeFromString<List<Row>>(it) }
                RatingCheck(rs.getString("isin"), rs.getObject("checked_at", OffsetDateTime::class.java).toInstant(),
                    rows?.map {
                        IssueRating(it.agency, it.grade, LocalDate.parse(it.published), it.objectType, it.action,
                            it.releaseUrl, it.confirmedAt?.let(Instant::parse))
                    }, rs.getString("check_stage")?.let(RatingStage::valueOf))
            }.list()
    }

    @Serializable
    private data class Row(val agency: String, val grade: String?, val published: String, val objectType: String, val action: String,
        val releaseUrl: String? = null, val confirmedAt: String? = null)
}
