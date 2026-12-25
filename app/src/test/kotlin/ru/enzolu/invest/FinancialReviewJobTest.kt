package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.schedule.FinancialReviewJob

class FinancialReviewJobTest {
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
