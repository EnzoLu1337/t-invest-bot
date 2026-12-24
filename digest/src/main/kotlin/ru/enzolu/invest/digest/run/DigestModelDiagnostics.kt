package ru.enzolu.invest.digest.run

import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import ru.enzolu.invest.domain.digest.NoCommentary
import ru.enzolu.invest.digest.render.escapeHtml

data class ModelResponseDiagnostic(
    val reason: NoCommentary,
    val response: String,
    val capturedAt: Instant,
)

/** Keeps one rejected response or local skip explanation for explicit owner-only inspection. */
class DigestModelDiagnostics(private val retention: Duration = Duration.ofHours(6)) {
    init { require(retention.isPositive) { "Diagnostic retention must be positive" } }

    private val last = AtomicReference<ModelResponseDiagnostic?>()

    fun record(reason: NoCommentary, response: String, capturedAt: Instant) {
        if (response.isNotBlank()) last.set(ModelResponseDiagnostic(reason, response, capturedAt))
    }

    internal fun clear() = last.set(null)

    fun consume(now: Instant): ModelResponseDiagnostic? {
        val current = last.getAndSet(null)
        if (current == null || Duration.between(current.capturedAt, now) > retention) return null
        return current
    }

    fun renderTelegram(now: Instant): String {
        val diagnostic = consume(now) ?: return "Непроверенный ответ модели не сохранён."
        if (diagnostic.reason == NoCommentary.DATA_OR_POLICY) return escapeHtml(diagnostic.response)
        val response = diagnostic.response
            .filter { it == '\n' || it == '\r' || it == '\t' || !it.isISOControl() }
            .let { bounded(it, MAX_TELEGRAM_CHARS) }
        val suffix = if (diagnostic.response.length > response.length) "\n… ответ сокращён" else ""
        return "<b>Непроверенный ответ модели</b> · причина ${diagnostic.reason.name}\n" +
            "<pre>${escapeHtml(response)}</pre>$suffix\nОтвет не прошёл проверки и не использовался в сводке."
    }

    private fun bounded(value: String, max: Int): String {
        val result = value.take(max)
        return if (result.lastOrNull()?.isHighSurrogate() == true) result.dropLast(1) else result
    }

    private companion object { const val MAX_TELEGRAM_CHARS = 3500 }
}
