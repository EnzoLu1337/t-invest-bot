package ru.enzolu.invest.schedule

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.AutomaticShadowRun

class SandboxAutomaticTradingJobTest {
    @Test
    fun `enabled job runs once at startup and then every minute`() {
        val actions = RecordingActions()
        val scheduler = RecordingScheduler(actions)
        val job = SandboxAutomaticTradingJob(true, actions::run, Clock.fixed(Instant.parse("2026-12-20T10:00:00Z"), ZoneOffset.UTC)) { scheduler }

        job.onReady()
        scheduler.fixedDelay?.first shouldBe Duration.ofMinutes(1)
        actions.runs shouldBe 1
        scheduler.fixedDelay?.second?.invoke()
        actions.runs shouldBe 2
        job.close()
    }

    @Test
    fun `disabled job does not create a scheduler`() {
        val actions = RecordingActions()
        var created = false
        val job = SandboxAutomaticTradingJob(false, actions::run, Clock.systemUTC()) {
            created = true
            RecordingScheduler(actions)
        }

        job.onReady()

        created shouldBe false
        actions.runs shouldBe 0
    }

    private class RecordingActions {
        var runs = 0
        fun run(): AutomaticShadowRun {
            runs++
            return AutomaticShadowRun(submitted = 0, skipped = 0, reconciled = 0)
        }
    }

    private class RecordingScheduler(private val actions: RecordingActions) : SandboxTradingScheduler {
        var fixedDelay: Pair<Duration, () -> Unit>? = null
        override fun initialize() = Unit
        override fun start(task: () -> Unit) = task()
        override fun fixedDelay(delay: Duration, task: () -> Unit) { fixedDelay = delay to task }
        override fun close() = Unit
    }
}
