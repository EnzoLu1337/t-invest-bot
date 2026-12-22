package ru.enzolu.invest.config

import java.time.Clock
import java.time.LocalDate
import ru.enzolu.invest.domain.digest.DigestPart
import ru.enzolu.invest.domain.digest.DigestRole
import ru.enzolu.invest.domain.digest.DigestRun
import ru.enzolu.invest.domain.digest.DigestRunStatus
import ru.enzolu.invest.domain.port.DigestRunStore

data class WebDigestResponse(
    val state: String,
    val date: String? = null,
    val status: String? = null,
    val generatedAt: String? = null,
    val parts: List<WebDigestPart> = emptyList(),
    val message: String? = null,
)

data class WebDigestPart(val ordinal: Int, val content: String, val status: String)

class WebDigestSource(private val store: DigestRunStore?, private val clock: Clock) {
    fun read(): WebDigestResponse {
        val digestStore = store
        if (digestStore == null) {
            return WebDigestResponse("UNAVAILABLE", message = "Хранилище сводок недоступно")
        }
        val today = clock.instant().atZone(java.time.ZoneId.of("Europe/Moscow")).toLocalDate()
        val snapshots = (0L..30L).flatMap { offset ->
            val date = today.minusDays(offset)
            runCatching {
                digestStore.tryWithDate(date) { locked ->
                    locked.runs().map { run -> WebDigestSnapshot(run, locked.parts(run.id)) }
                }.orEmpty()
            }.getOrDefault(emptyList())
        }
        val selected = snapshots.asSequence()
            .filter { it.run.role == DigestRole.OFFICIAL && it.parts.isNotEmpty() }
            .sortedWith(compareByDescending<WebDigestSnapshot> { it.run.startedAt }.thenByDescending { it.run.id })
            .firstOrNull()
            ?: return WebDigestResponse("UNAVAILABLE", message = "Сохранённая сводка ещё не доставлена")
        val state = when {
            selected.run.status == DigestRunStatus.SENT -> "FRESH"
            selected.parts.any { it.status.name in setOf("UNKNOWN", "FAILED", "PENDING", "IN_FLIGHT") } -> "PARTIAL"
            else -> "INCOMPLETE"
        }
        return WebDigestResponse(
            state = state,
            date = selected.run.date.toString(),
            status = selected.run.status.name,
            generatedAt = selected.run.startedAt.toString(),
            parts = selected.parts.sortedBy { it.ordinal }.map { it.toWeb() },
            message = if (state == "FRESH") null else "Доставка сводки завершена не полностью.",
        )
    }
}

private data class WebDigestSnapshot(val run: DigestRun, val parts: List<DigestPart>)

private fun DigestPart.toWeb() = WebDigestPart(ordinal + 1, html.toPlainDigestText(), status.name)

private fun String.toPlainDigestText(): String = replace(Regex("<[^>]*>"), "")
    .replace("&nbsp;", " ")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&amp;", "&")
    .replace("&quot;", "\"")
