package ru.enzolu.invest.broker.tinvest

import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.time.Duration
import org.junit.jupiter.api.Test

class GrpcRetryTest {

    private val sleeps = mutableListOf<Duration>()
    private val retry = GrpcRetry(sleeper = { sleeps += it })

    @Test
    fun `retries transient failures with doubling delays`() {
        var calls = 0

        val result = retry.call { if (++calls < 3) throw Status.UNAVAILABLE.asRuntimeException() else "ok" }

        result shouldBe "ok"
        calls shouldBe 3
        sleeps shouldBe listOf(Duration.ofSeconds(1), Duration.ofSeconds(2))
    }

    @Test
    fun `gives up after three retries`() {
        var calls = 0

        shouldThrow<StatusRuntimeException> {
            retry.call<String> { calls++; throw Status.UNAVAILABLE.asRuntimeException() }
        }
        calls shouldBe 4
    }

    @Test
    fun `does not retry permanent failures`() {
        var calls = 0

        shouldThrow<StatusRuntimeException> {
            retry.call<String> { calls++; throw Status.UNAUTHENTICATED.asRuntimeException() }
        }
        calls shouldBe 1
    }
}
