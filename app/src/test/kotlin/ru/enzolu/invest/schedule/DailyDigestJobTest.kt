package ru.enzolu.invest.schedule

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.run.AutomaticAttempt
import ru.enzolu.invest.digest.run.RunReply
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
        scheduler.fixedDelay!!.second()
        actions.events shouldContainExactly listOf("recover", "recover")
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

    @Test
    fun `missed startup admission waits for successful recovery and stops after the first successful attempt`() {
        val actions = RecordingActions().apply { recoveryFailure = SQLException("synthetic recovery failure") }
        val scheduler = RecordingScheduler(actions)
        val clock = clock()
        DailyDigestJob(actions, true, clock, { scheduler }).use { job ->
            job.onReady()
            val recover = scheduler.fixedDelay!!.second
            clock.advance(300)
            recover()
            actions.events shouldContainExactly listOf("recover", "recover")
            actions.recoveryFailure = null
            recover()
            clock.advance(300)
            recover()
            actions.events shouldContainExactly listOf("recover", "recover", "recover", "automatic:SCHEDULED", "recover")
        }
    }

    @Test
    fun `only deferred admission gets a retry and a closed session stops further attempts`() {
        val actions = RecordingActions().apply {
            outcome = AutomaticAttempt(RunReply.Skipped, retryAdmission = true)
        }
        val scheduler = RecordingScheduler(actions)
        val clock = clock()
        DailyDigestJob(actions, true, clock, { scheduler }).use { job ->
            job.onReady()
            val recover = scheduler.fixedDelay!!.second
            actions.outcome = AutomaticAttempt(RunReply.Skipped)
            repeat(3) {
                clock.advance(300)
                recover()
            }
            actions.events shouldContainExactly listOf("recover", "automatic:STARTUP", "recover",
                "automatic:SCHEDULED", "recover", "recover")
        }
    }

    @Test
    fun `scheduled admission failures retry at five minute intervals at most three times`() {
        val actions = RecordingActions()
        val scheduler = RecordingScheduler(actions)
        val clock = clock().apply { advance(-60) }
        DailyDigestJob(actions, true, clock, { scheduler }).use { job ->
            job.onReady()
            val recover = scheduler.fixedDelay!!.second
            actions.automaticFailure = SQLException("synthetic admission failure")
            clock.advance(60)
            scheduler.cron!!.third()
            clock.advance(299)
            recover()
            actions.events.count { it == "automatic:SCHEDULED" } shouldBe 1
            clock.advance(1)
            recover()
            actions.events.count { it == "automatic:SCHEDULED" } shouldBe 2
            repeat(5) {
                clock.advance(300)
                recover()
            }
            actions.events.count { it == "automatic:SCHEDULED" } shouldBe 4
        }
    }

    @Test
    fun `a pending admission retry cannot cross the Moscow cutoff or carry into another trading day`() {
        val actions = RecordingActions().apply { automaticFailure = SQLException("synthetic admission failure") }
        val scheduler = RecordingScheduler(actions)
        val clock = clock()
        DailyDigestJob(actions, true, clock, { scheduler }).use { job ->
            job.onReady()
            val recover = scheduler.fixedDelay!!.second
            clock.advance(225 * 60L)
            recover()
            clock.advance(20 * 3600L + 15 * 60L)
            recover()
            actions.events shouldContainExactly listOf("recover", "automatic:STARTUP", "recover", "recover")
        }
    }

    private fun clock() = TestClock()

    private class TestClock : Clock() {
        private var now = Instant.parse("2026-12-08T16:15:00Z")
        fun advance(seconds: Long) { now = now.plusSeconds(seconds) }
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneId.of("UTC")
        override fun withZone(zone: ZoneId): Clock = Clock.fixed(now, zone)
    }

    private class RecordingActions : DigestJobActions {
        val events = mutableListOf<String>()
        var recoveryFailure: Exception? = null
        var automaticFailure: Exception? = null
        var outcome = AutomaticAttempt(RunReply.Delivered)
        override fun recover() {
            events += "recover"
            recoveryFailure?.let { throw it }
        }
        override fun automatic(kind: DigestRunKind): AutomaticAttempt {
            events += "automatic:$kind"
            automaticFailure?.let { throw it }
            return outcome
        }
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
