package ru.enzolu.invest.domain.digest

import io.kotest.assertions.throwables.shouldThrow
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid

class TradeCloseTest {
    @Test
    fun `trade closes reject invalid quantity price and reason combinations`() {
        val uid = InstrumentUid("invalid-close")
        val now = Instant.parse("2026-12-01T16:30:00Z")
        val one = "1".toBigDecimal()
        for (invalid in listOf("0", "-1").map(String::toBigDecimal)) {
            shouldThrow<IllegalArgumentException> { TradeClose(1, uid, now, one, invalid) }
            shouldThrow<IllegalArgumentException> { TradeClose(1, uid, now, invalid, null) }
        }
        shouldThrow<IllegalArgumentException> { TradeClose(1, uid, now, null, one) }
        shouldThrow<IllegalArgumentException> { TradeClose(1, uid, now, null, null, CloseReason.EXECUTED) }
        for (reason in listOf(CloseReason.EXPIRED, CloseReason.INVALIDATED)) {
            shouldThrow<IllegalArgumentException> { TradeClose(1, uid, now, one, null, reason) }
        }
    }
}
