package ru.enzolu.invest.storage

import java.time.LocalDate
import java.time.Instant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import ru.enzolu.invest.domain.port.IssueExcerpt
import ru.enzolu.invest.domain.port.LastIssue

@Repository
class JdbcLastIssue(private val jdbc: JdbcClient) : LastIssue {
    override fun firstPart(): IssueExcerpt? = jdbc.sql("""
        select r.run_date, p.html, exists(select 1 from digest_message_part m where m.run_id = r.id and m.ordinal > 1)
        from digest_run r join digest_message_part p on p.run_id = r.id and p.ordinal = 1
        where r.role = 'OFFICIAL' and r.status = 'SENT' and p.status = 'SENT'
        order by r.run_date desc limit 1
    """.trimIndent()).query { rs, _ ->
        IssueExcerpt(rs.getObject(1, LocalDate::class.java), rs.getString(2), rs.getBoolean(3))
    }.optional().orElse(null)

    override fun lastPublishedAt(): Instant? = jdbc.sql("""
        select r.finished_at
        from digest_run r
        where r.role = 'OFFICIAL' and r.status = 'SENT' and r.finished_at is not null
        order by r.run_date desc, r.id desc limit 1
    """.trimIndent()).query { rs, _ -> rs.getTimestamp(1).toInstant() }.optional().orElse(null)
}
