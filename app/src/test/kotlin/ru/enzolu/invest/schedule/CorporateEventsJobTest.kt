package ru.enzolu.invest.schedule

import io.kotest.matchers.shouldBe
import java.util.ArrayDeque
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Test

class CorporateEventsJobTest {
    private val worker = QueuedCorporateWorker()

    @Test
    fun `readiness and scheduled triggers share one pending refresh`() {
        var refreshes = 0
        lateinit var job: CorporateEventsJob
        job = CorporateEventsJob({
            if (++refreshes == 1) job.scheduled()
        }, worker)

        job.ready()
        job.scheduled()
        refreshes shouldBe 0
        worker.pending shouldBe 1

        worker.runNext()
        refreshes shouldBe 1
        worker.pending shouldBe 0
        job.scheduled()
        worker.runNext()
        refreshes shouldBe 2
    }

    @Test
    fun `a failed refresh or rejected submission does not block the next trigger`() {
        var refreshes = 0
        val job = CorporateEventsJob({
            if (++refreshes == 1) error("synthetic refresh failure")
        }, worker)

        worker.rejectNext = true
        job.ready()
        worker.pending shouldBe 0
        job.scheduled()
        worker.runNext()
        refreshes shouldBe 1
        job.scheduled()
        worker.runNext()
        refreshes shouldBe 2
    }

    @Test
    fun `interrupted refresh preserves interruption and releases admission`() {
        var refreshes = 0
        val job = CorporateEventsJob({ if (++refreshes == 1) throw InterruptedException() }, worker)

        job.ready()
        try {
            worker.runNext()
            Thread.currentThread().isInterrupted shouldBe true
        } finally {
            Thread.interrupted()
        }
        job.scheduled()
        worker.runNext()
        refreshes shouldBe 2
    }

    @Test
    fun `destroy discards queued work and subsequent rejections leave admission released`() {
        val job = CorporateEventsJob({ error("shutdown must discard this refresh") }, worker)

        job.ready()
        worker.pending shouldBe 1
        job.destroy()
        worker.isShutdown shouldBe true
        worker.pending shouldBe 0
        job.ready()
        job.scheduled()
        worker.submissions shouldBe 3
        worker.pending shouldBe 0
    }
}

/** Runs submitted work only when the test advances it, including readiness work in Spring tests. */
internal class QueuedCorporateWorker : AbstractExecutorService() {
    private val queue = ArrayDeque<Runnable>()
    private var stopped = false
    var rejectNext = false
    var submissions = 0
        private set
    val pending get() = queue.size

    fun runNext() = queue.removeFirst().run()

    override fun execute(command: Runnable) {
        submissions++
        if (stopped || rejectNext) {
            rejectNext = false
            throw RejectedExecutionException()
        }
        queue.addLast(command)
    }

    override fun shutdown() { stopped = true }
    override fun shutdownNow(): List<Runnable> {
        shutdown()
        return queue.toList().also { queue.clear() }
    }
    override fun isShutdown() = stopped
    override fun isTerminated() = stopped && queue.isEmpty()
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
}
