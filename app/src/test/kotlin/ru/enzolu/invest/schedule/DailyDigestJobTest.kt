package ru.enzolu.invest.schedule

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.DigestRunKind

class DailyDigestJobTest {
    @Test
    fun `startup recovery runs before catchup and repeat readiness registers schedules once`() {
        val actions = RecordingActions()
        val scheduler = RecordingScheduler(actions)
        val job = DailyDigestJob(actions, automaticEnabled = true, clock(), { scheduler })

        job.onReady()
        job.onReady()

        actions.events.take(2) shouldContainExactly listOf("recover", "automatic:STARTUP")
        scheduler.fixedDelay?.first shouldBe Duration.ofSeconds(30)
        scheduler.cron?.first shouldBe "0 15 19 * * MON-FRI"
        scheduler.cron?.second shouldBe ZoneId.of("Europe/Moscow")
        scheduler.startCalls shouldBe 1
        scheduler.fixedDelayCalls shouldBe 1
        scheduler.cronCalls shouldBe 1
        job.close()
    }

    @Test
    fun `disabled automation still recovers but never catches up or schedules auto trigger`() {
        val actions = RecordingActions()
        val scheduler = RecordingScheduler(actions)
        val job = DailyDigestJob(actions, automaticEnabled = false, clock(), { scheduler })

        job.onReady()

        actions.events shouldContainExactly listOf("recover")
        scheduler.fixedDelay?.first shouldBe Duration.ofSeconds(30)
        scheduler.cron shouldBe null
        scheduler.startCalls shouldBe 1
        scheduler.fixedDelayCalls shouldBe 1
        job.close()
    }

    @Test
    fun `startup SQL failure skips catchup but still installs cron and periodic recovery`() {
        val actions = RecordingActions().apply { recoveryFailure = SQLException("synthetic recovery failure") }
        val scheduler = RecordingScheduler(actions)
        DailyDigestJob(actions, automaticEnabled = true, clock(), { scheduler }).use { job ->
            job.onReady()

            actions.events shouldContainExactly listOf("recover")
            scheduler.fixedDelayCalls shouldBe 1
            scheduler.cronCalls shouldBe 1
        }
    }

    @Test
    fun `startup interruption remains visible and skips catchup without skipping registrations`() {
        val actions = RecordingActions().apply { recoveryFailure = InterruptedException("synthetic interruption") }
        val scheduler = RecordingScheduler(actions)
        try {
            DailyDigestJob(actions, automaticEnabled = true, clock(), { scheduler }).use { job ->
                job.onReady()

                Thread.currentThread().isInterrupted shouldBe true
                actions.events shouldContainExactly listOf("recover")
                scheduler.fixedDelayCalls shouldBe 1
                scheduler.cronCalls shouldBe 1
            }
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `scheduled callback calls runner automatic and does not bypass its admission rules`() {
        val actions = RecordingActions()
        val scheduler = RecordingScheduler(actions)
        val job = DailyDigestJob(actions, automaticEnabled = true, clock(), { scheduler })
        job.onReady()
        scheduler.cron!!.third()

        actions.events shouldContainExactly listOf("recover", "automatic:STARTUP", "automatic:SCHEDULED")
        job.close()
    }

    private fun clock(): Clock = Clock.fixed(Instant.parse("2026-12-08T16:15:00Z"), ZoneId.of("UTC"))

    private class RecordingActions : DigestJobActions {
        val events = mutableListOf<String>()
        var recoveryFailure: Exception? = null
        override fun recover() {
            events += "recover"
            recoveryFailure?.let { throw it }
        }
        override fun automatic(kind: DigestRunKind) { events += "automatic:$kind" }
    }

    private class RecordingScheduler(private val actions: RecordingActions) : DigestJobScheduler {
        var startCalls = 0
        var fixedDelayCalls = 0
        var cronCalls = 0
        var fixedDelay: Pair<Duration, () -> Unit>? = null
        var cron: Triple<String, ZoneId, () -> Unit>? = null

        override fun initialize() = Unit
        override fun start(task: () -> Unit) {
            startCalls++
            task()
        }
        override fun fixedDelay(delay: Duration, task: () -> Unit) {
            fixedDelayCalls++
            fixedDelay = delay to task
        }
        override fun cron(expression: String, zone: ZoneId, task: () -> Unit) {
            cronCalls++
            cron = Triple(expression, zone, task)
        }
        override fun close() = Unit
    }
}
