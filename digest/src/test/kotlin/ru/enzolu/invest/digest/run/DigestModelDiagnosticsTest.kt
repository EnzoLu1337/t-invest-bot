package ru.enzolu.invest.digest.run

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.NoCommentary

class DigestModelDiagnosticsTest {
    @Test
    fun `diagnostic response is available once and expires`() {
        val diagnostics = DigestModelDiagnostics(Duration.ofMinutes(10))
        val capturedAt = Instant.parse("2026-12-22T18:00:00Z")
        diagnostics.record(NoCommentary.VALIDATION_FAILED, "<raw>", capturedAt)

        diagnostics.consume(capturedAt) shouldBe ModelResponseDiagnostic(NoCommentary.VALIDATION_FAILED, "<raw>", capturedAt)
        diagnostics.consume(capturedAt).shouldBeNull()

        diagnostics.record(NoCommentary.INVALID_RESPONSE, "bad", capturedAt)
        diagnostics.consume(capturedAt.plus(Duration.ofMinutes(11))).shouldBeNull()
    }

    @Test
    fun `telegram diagnostic escapes and marks unverified response`() {
        val diagnostics = DigestModelDiagnostics()
        val capturedAt = Instant.parse("2026-12-22T18:00:00Z")
        diagnostics.record(NoCommentary.VALIDATION_FAILED, "<bad>&", capturedAt)

        val html = diagnostics.renderTelegram(capturedAt)
        html shouldBe "<b>Непроверенный ответ модели</b> · причина VALIDATION_FAILED\n" +
            "<pre>&lt;bad&gt;&amp;</pre>\nОтвет не прошёл проверки и не использовался в сводке."
        diagnostics.renderTelegram(capturedAt) shouldBe "Непроверенный ответ модели не сохранён."
    }
}
