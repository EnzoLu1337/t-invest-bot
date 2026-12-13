package ru.enzolu.invest.storage.market

import java.sql.Types
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.market.IssueRating
import ru.enzolu.invest.domain.market.RatingCheck
import ru.enzolu.invest.domain.port.IssueRatingRepository

@Repository
class JdbcIssueRatingRepository(private val jdbc: JdbcClient) : IssueRatingRepository {
    override fun append(check: RatingCheck) {
        val payload = check.rows?.map { Row(it.agency, it.grade, it.published.toString(), it.objectType, it.action) }
        jdbc.sql("insert into issue_rating_check (isin, checked_at, observations) values (:isin, :at, cast(:rows as jsonb))")
            .param("isin", check.isin).param("at", check.checkedAt.atOffset(UTC))
            .param("rows", payload?.let { Json.encodeToString(it) }, Types.VARCHAR).update()
    }

    override fun latest(isins: Set<String>, asOf: Instant): Map<String, RatingCheck> {
        if (isins.isEmpty()) return emptyMap()
        return jdbc.sql("""
            select distinct on (isin) isin, checked_at, observations from issue_rating_check
            where isin in (:isins) and checked_at <= :at order by isin, checked_at desc
        """.trimIndent()).param("isins", isins).param("at", asOf.atOffset(UTC))
            .query { rs, _ ->
                val rows = rs.getString("observations")?.let { Json.decodeFromString<List<Row>>(it) }
                RatingCheck(rs.getString("isin"), rs.getObject("checked_at", OffsetDateTime::class.java).toInstant(),
                    rows?.map { IssueRating(it.agency, it.grade, LocalDate.parse(it.published), it.objectType, it.action) })
            }.list().associateBy { it.isin }
    }

    @Serializable
    private data class Row(val agency: String, val grade: String?, val published: String, val objectType: String, val action: String)
}
