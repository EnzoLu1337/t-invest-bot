package ru.enzolu.invest.storage

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Transactional
import ru.enzolu.invest.domain.port.MacroCalendar
import ru.enzolu.invest.domain.port.MacroEvent
import ru.enzolu.invest.domain.port.MacroKind

@Repository
class JdbcMacroCalendar(private val jdbc: JdbcClient) : MacroCalendar {
    @Transactional
    override fun record(events: List<MacroEvent>) {
        for (event in events.sortedWith(compareBy({ it.kind }, { it.sourceId }, { it.day }, { it.value }))) {
            jdbc.sql("""
                insert into macro_calendar_event(kind, source_id, published_at, event_day, detail)
                values (?, ?, ?, ?, ?) on conflict do nothing
            """.trimIndent()).params(event.kind.name, event.sourceId, event.publishedAt.atOffset(UTC), event.day, event.value)
                .update()
        }
    }

    override fun recent(through: Instant): List<MacroEvent> = jdbc.sql("""
        select kind, source_id, published_at, event_day, detail from macro_calendar_event
        where published_at <= ?
        order by published_at desc, event_day desc, kind, source_id desc, detail limit 12
    """.trimIndent()).param(through.atOffset(UTC)).query { row, _ ->
        MacroEvent(MacroKind.valueOf(row.getString("kind")), row.getLong("source_id"),
            row.getObject("published_at", OffsetDateTime::class.java).toInstant(),
            row.getObject("event_day", LocalDate::class.java), row.getString("detail"))
    }.list()
}
