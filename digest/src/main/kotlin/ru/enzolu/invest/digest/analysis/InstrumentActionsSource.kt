package ru.enzolu.invest.digest.analysis

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.time.OffsetDateTime
import ru.enzolu.invest.domain.time.MOSCOW
import ru.enzolu.invest.analytics.portfolio.InstrumentAction
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.digest.policy.StringYaml
import ru.enzolu.invest.domain.instrument.InstrumentUid

/** Null means the configured evidence cannot be used, not an empty history. */
fun interface InstrumentActionsSource {
    fun load(): InstrumentActions?
}

class FileInstrumentActionsSource(private val path: Path) : InstrumentActionsSource {
    override fun load(): InstrumentActions? = try {
        if (Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            InstrumentActions(emptyList())
        } else {
            val root = StringYaml.load(Files.readString(path)) as Map<*, *>
            require(root.keys == setOf("actions"))
            InstrumentActions((root["actions"] as List<*>).map { row ->
                require(row is Map<*, *>)
                val dateOnly = "trading_date" in row
                val timeKey = if (dateOnly) "trading_date" else "effective_at"
                require(row.keys == setOf("from", "to", timeKey, "new_units", "old_units", "source"))
                fun field(key: String) = (row[key] as String).trim()
                val boundary = if (dateOnly) LocalDate.parse(field(timeKey)).atStartOfDay(MOSCOW).toInstant()
                    else OffsetDateTime.parse(field(timeKey)).toInstant()
                InstrumentAction(
                    InstrumentUid(field("from")), InstrumentUid(field("to")), boundary,
                    field("new_units").toInt(), field("old_units").toInt(), field("source"),
                )
            })
        }
    } catch (_: Exception) {
        // Never echo parser diagnostics or local evidence into a bot response.
        null
    }
}
