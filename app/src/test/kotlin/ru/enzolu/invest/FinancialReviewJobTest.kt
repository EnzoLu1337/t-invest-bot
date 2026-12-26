package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.springframework.scheduling.annotation.Scheduled
import ru.enzolu.invest.schedule.FinancialReviewJob
import ru.enzolu.invest.schedule.QueuedCorporateWorker

class FinancialReviewJobTest {
    @Test
    fun `weekday catch up runs after portfolio collection and before the official digest`() {
        val schedule = FinancialReviewJob::class.java.getDeclaredMethod("prepareDigest")
            .getAnnotation(Scheduled::class.java)
        schedule.cron shouldBe "0 10 19 * * MON-FRI"
        schedule.zone shouldBe "Europe/Moscow"
    }

    @Test
    fun `evening catch up never repeats financial refreshes or queues behind a pending or running selection`() {
        val worker = QueuedCorporateWorker()
        val steps = mutableListOf<String>()
        lateinit var job: FinancialReviewJob
        job = FinancialReviewJob(
            refreshPublic = { steps.add("public"); job.prepareDigest(); 0 },
            refreshBroker = { steps.add("broker"); 0 },
            scheduleSelection = { steps.add("selection"); job.prepareDigest() },
            automaticDigestEnabled = true, financialsCron = "0 15 10 * * *", worker = worker,
        )
        job.submit()
        job.prepareDigest()
        worker.pending shouldBe 1
        worker.runNext()
        worker.pending shouldBe 0
        steps shouldBe listOf("public", "broker", "selection")

        job.prepareDigest()
        job.prepareDigest()
        worker.pending shouldBe 1
        steps.size shouldBe 3
        worker.runNext()
        worker.pending shouldBe 0
        steps shouldBe listOf("public", "broker", "selection", "selection")
    }

    @Test
    fun `evening catch up requires both automatic digests and an enabled financial schedule`() {
        for ((automatic, cron) in listOf(false to "0 15 10 * * *", true to Scheduled.CRON_DISABLED)) {
            val worker = QueuedCorporateWorker()
            val job = FinancialReviewJob({ 0 }, { 0 }, {}, automatic, cron, worker)
            job.prepareDigest()
            worker.submissions shouldBe 0
        }
    }

    @Test
    fun `rejection and selection failures leave the next trigger eligible`() {
        val worker = QueuedCorporateWorker()
        var calls = 0
        val job = FinancialReviewJob({ 0 }, { 0 }, {
            if (++calls == 1) error("synthetic")
        }, automaticDigestEnabled = true, financialsCron = "0 15 10 * * *", worker = worker)
        worker.rejectNext = true
        job.submit()
        job.prepareDigest()
        worker.runNext()
        job.prepareDigest()
        worker.runNext()
        calls shouldBe 2
    }

    @Test
    fun `daily catch up isolates upstream failures from weekly scheduling`() {
        val scheduled = java.util.concurrent.CountDownLatch(1)
        val steps = mutableListOf<String>()
        val job = FinancialReviewJob(
            refreshPublic = { steps.add("public"); error("synthetic") },
            refreshBroker = { steps.add("broker"); error("synthetic") },
            scheduleSelection = { steps.add("selection"); scheduled.countDown() },
        )
        try {
            job.submit()
            scheduled.await(5, java.util.concurrent.TimeUnit.SECONDS) shouldBe true
            steps shouldBe listOf("public", "broker", "selection")
        } finally {
            job.destroy()
        }
    }
}
