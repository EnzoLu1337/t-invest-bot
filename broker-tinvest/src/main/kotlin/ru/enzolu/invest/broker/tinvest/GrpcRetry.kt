package ru.enzolu.invest.broker.tinvest

import io.grpc.Status
import io.grpc.StatusRuntimeException
import java.time.Duration

/** Spec §17: T-API calls are retried 3 times with backoff on transient statuses; other statuses fail at once. */
class GrpcRetry(
    private val retries: Int = 3,
    private val initialDelay: Duration = Duration.ofSeconds(1),
    private val sleeper: (Duration) -> Unit = { Thread.sleep(it) },
) {
    fun <T> call(block: () -> T): T {
        var delay = initialDelay
        repeat(retries) {
            try {
                return block()
            } catch (e: StatusRuntimeException) {
                if (e.status.code !in RETRYABLE) throw e
                sleeper(delay)
                delay = delay.multipliedBy(2)
            }
        }
        return block()
    }

    private companion object {
        val RETRYABLE = setOf(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED, Status.Code.RESOURCE_EXHAUSTED)
    }
}
