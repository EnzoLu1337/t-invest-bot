package ru.enzolu.invest.analytics.policy

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.policy.TradeSide

class RecommendationTrackingTest {
    private val uid = InstrumentUid("test-share")
    private val issued = Instant.parse("2026-12-01T16:30:00Z")
    private val end = LocalDate.of(2026, 12, 4)
    private val next = Instant.parse("2026-12-02T16:00:00Z")
    private val upper = BigDecimal("100")
    private val signal = TrackedTrade(7L, uid, TradeSide.BUY, issued, end, CurrencyCode.RUB,
        requestedUnits = BigDecimal("3"), entry = Entry.Range(BigDecimal("95"), upper), below = BigDecimal("90"), above = BigDecimal("115"))
    private fun session(low: String, high: String) = MainSessionRange(uid, next, CurrencyCode.RUB,
        BigDecimal(low), BigDecimal(high))
    private fun execution(id: String, units: String, price: String) =
        Operation(id, 7L, null, next.plusSeconds(5), OperationType.BUY, "BUY", OperationState.EXECUTED,
            uid, BigDecimal(units), Money.of(price, CurrencyCode.RUB), Money.of("-1000", CurrencyCode.RUB))

    @Test
    fun `matching stops at requested units and does not count unrelated later purchases`() {
        val fills = listOf(execution("1", "2", "95"), execution("2", "4", "98").copy(ts = next.plusSeconds(10)),
            execution("3", "7", "99").copy(ts = next.plusSeconds(15)))
        val result = signal.track(next.plusSeconds(20), listOf(session("95", "100")), fills.reversed())
        result.executedQuantity shouldBe BigDecimal("3")
        result.averagePrice shouldBe Money.of("96", CurrencyCode.RUB)
        result.closedAt shouldBe next.plusSeconds(10)
    }

    @Test
    fun `only dated matching events can open and invalidate a recommendation`() {
        val onEvent = signal.copy(entry = Entry.Event("report"), invalidatingEvents = setOf("withdrawal"))
        val report = ConfirmedEvent(uid, "report", next.minusSeconds(30))
        val stop = ConfirmedEvent(uid, "withdrawal", next)
        fun status(vararg news: ConfirmedEvent) = onEvent.track(next, emptyList(), emptyList(), news.toList()).status
        status(report.copy(at = issued), report.copy(uid = InstrumentUid("other"))) shouldBe SignalStatus.ACTIVE
        status(report, stop.copy(at = next.plusSeconds(1))) shouldBe SignalStatus.TRIGGERED
        status(report, stop) shouldBe SignalStatus.CANCELLED
        status(report.copy(at = next), stop) shouldBe SignalStatus.CANCELLED
    }

    @Test
    fun `range contact triggers even if close lies outside it and invalidation takes precedence`() {
        val tracked = signal.track(next, listOf(session("100", "110")), emptyList())
        tracked.status shouldBe SignalStatus.TRIGGERED
        tracked.triggeredAt shouldBe next
        tracked.triggerPrice shouldBe null
        signal.track(next, listOf(session("89", "110")), emptyList()).status shouldBe SignalStatus.CANCELLED
        signal.track(next, listOf(session("91", "116")), emptyList()).status shouldBe SignalStatus.CANCELLED
        signal.track(next, listOf(session("102", "110")), emptyList()).nearTrigger shouldBe true
        signal.track(next, listOf(session("103", "110")), emptyList()).nearTrigger shouldBe false
    }

    @Test
    fun `only subsequent completed sessions in the same quote unit count and expiry uses Moscow`() {
        val range = session("95", "105")
        val unusable = listOf(range.copy(endedAt = issued.plusSeconds(10)),
            range.copy(endedAt = next.plusSeconds(1)), range.copy(currency = CurrencyCode.USD),
            range.copy(uid = InstrumentUid("other")))
        signal.track(next, unusable, emptyList()).status shouldBe SignalStatus.ACTIVE
        signal.track(Instant.parse("2026-12-04T20:59:59Z"), emptyList(), emptyList()).status shouldBe SignalStatus.ACTIVE
        signal.track(Instant.parse("2026-12-04T21:00:00Z"), emptyList(), emptyList()).status shouldBe SignalStatus.EXPIRED
    }

    @Test
    fun `executed units and weighted average use only matching fills after issue and by cutoff`() {
        val buy = execution("1", "2", "96")
        val unrelated = listOf(buy.copy(accountId = 8), buy.copy(instrumentUid = InstrumentUid("other")),
            buy.copy(ts = issued), buy.copy(type = OperationType.SELL), buy.copy(state = OperationState.CANCELED),
            buy.copy(ts = next.plusSeconds(90)))
        val trades = unrelated + listOf(buy, execution("2", "1", "99"))
        val result = signal.track(next.plusSeconds(10), listOf(session("94", "105")), trades)
        result.status shouldBe SignalStatus.EXECUTED
        result.executedQuantity shouldBe BigDecimal("3")
        result.averagePrice shouldBe Money.of("97", CurrencyCode.RUB)
        result.closedAt shouldBe buy.ts
        signal.track(next.plusSeconds(10), emptyList(), trades).status shouldBe SignalStatus.ACTIVE
    }

    @Test
    fun `execution before later invalidation survives and missing prices never imply a zero fill price`() {
        val buy = execution("1", "2", "96").copy(price = null, ts = issued.plusSeconds(60))
        val now = signal.copy(entry = Entry.Now)
        val result = now.track(next, listOf(session("80", "100")), listOf(buy))
        result.status shouldBe SignalStatus.EXECUTED
        result.averagePrice shouldBe null
        result.executedQuantity shouldBe BigDecimal("2")
        val invalidated = now.track(next.plusSeconds(30), listOf(session("80", "100")), listOf(execution("2", "1", "95")))
        invalidated.status shouldBe SignalStatus.CANCELLED
    }
}
