package ru.enzolu.invest.analytics.portfolio

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class InstrumentHistoryTest {
    private val a = InstrumentUid("old")
    private val b = InstrumentUid("new")
    private val c = InstrumentUid("independent")
    private val start = Instant.parse("2026-03-01T10:00:00Z")
    private fun rub(value: Int) = Money.of(value.toString(), CurrencyCode.RUB)
    private fun trade(uid: InstrumentUid?, at: Long, quantity: Int, payment: Int) = Operation(
        "op-$uid-$at", 1, null, start.plusSeconds(at), if (payment < 0) OperationType.BUY else OperationType.SELL,
        "trade", OperationState.EXECUTED, uid, quantity.toBigDecimal(), null, rub(payment),
    )
    private fun snapshot(vararg balances: Pair<InstrumentUid, Int>) = PortfolioSnapshot(
        1, LocalDate.parse("2026-03-01"), start.plusSeconds(10), rub(1000), rub(500),
        balances.map { (uid, q) -> Position(uid, q.toBigDecimal(), rub(500), null, null, null, null) }, operationsSynced = true,
    )
    private fun action(from: InstrumentUid, to: InstrumentUid, at: Long, units: Int = 1, old: Int = 1) =
        InstrumentAction(from, to, start.plusSeconds(at), units, old, "issuer bulletin")
    private val known = listOf(a, b, c).associateWith { InstrumentType.SHARE }

    @Test
    fun `margin cash entries stay in the ledger without implying security movements`() {
        val cash = listOf("MARGIN_FEE", "ACCRUING_VARMARGIN", "WRITING_OFF_VARMARGIN").mapIndexed { i, kind ->
            trade(null, i.toLong(), 1, listOf(-7, 5, -2)[i]).copy(
                type = OperationType.OTHER, rawType = "OPERATION_TYPE_$kind", quantity = null,
            )
        }
        val result = InstrumentHistory.reconcile(snapshot(), cash, known)
        result.missingUidCount shouldBe 0
        result.partial shouldBe false
        OperationLedger.summarize(cash, CurrencyCode.RUB).other shouldBe rub(-4)
        OperationLedger.externalFlowsByDate(cash, CurrencyCode.RUB).isEmpty() shouldBe true
        InstrumentHistory.reconcile(snapshot(), cash + cash.first().copy(rawType = "UNKNOWN"), known).missingUidCount shouldBe 1
    }

    @Test
    fun `account service fee is a cash expense not an unidentified security`() {
        val fee = trade(null, 3, 1, -6).copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_SERVICE_FEE", quantity = null)
        InstrumentHistory.reconcile(snapshot(), independent + fee, known) shouldBe
            InstrumentHistory.reconcile(snapshot(), independent, known)
        OperationLedger.summarize(listOf(fee), CurrencyCode.RUB).other shouldBe rub(-6)
    }

    @Test
    fun `only explicit derivative evidence excludes trades and expirations while conflicts remain visible`() {
        val future = trade(a, 1, 1, -7).copy(instrumentKind = "INSTRUMENT_TYPE_FUTURES")
        val option = trade(b, 2, 1, -9).copy(instrumentKind = "INSTRUMENT_TYPE_OPTION")
        val expiry = trade(b, 3, 1, 1).copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_OPTION_EXPIRATION")
        val ops = listOf(future, option, expiry, option.copy(instrumentUid = null))
        InstrumentHistory.reconcile(snapshot(), ops, emptyMap()).partial shouldBe false
        InstrumentHistory.reconcile(snapshot(), ops, known).unmatched.toSet() shouldBe setOf(a, b)
        val unknown = trade(c, 4, 1, -8).copy(instrumentKind = "UNRECOGNIZED:999")
        val report = InstrumentHistory.reconcile(snapshot(), ops + unknown + unknown.copy(instrumentUid = null), emptyMap())
        report.unmatched shouldBe listOf(c)
        report.missingUidCount shouldBe 1
    }

    private val independent = listOf(trade(c, 1, 1, -50), trade(c, 2, 1, 60))

    @Test
    fun `split after partial sale then conversion preserves order and aggregate payment`() {
        val trades = listOf(trade(a, 1, 3, -300), trade(a, 2, 2, -300), trade(a, 3, 1, 120),
            trade(b, 7, 7, 280), trade(b, 10, 5, 270))
        val events = InstrumentActions(listOf(action(a, b, 5), action(a, a, 4, 3)))
        // 20 before split, then 280 - (200 + 50) and 270 - 250.
        val result = InstrumentHistory.reconcile(snapshot(), trades.reversed(), known, events)
        result.byInstrument shouldBe listOf(RealizedPnl(b, rub(70)))
        result.partial shouldBe false
        result.appliedActions shouldBe 2
        trades.first().quantity shouldBe BigDecimal("3")
    }

    @Test
    fun `an event converts only open lots not later trades or another account`() {
        val trades = listOf(trade(a, 1, 1, -90), trade(a, 4, 2, -80), trade(a, 5, 4, 200),
            trade(a, 6, 9, -900).copy(accountId = 2), trade(a, 11, 1, 10),
            trade(a, 8, 1, 10).copy(state = OperationState.CANCELED))
        val result = InstrumentHistory.reconcile(snapshot(a to 1), trades, known,
            InstrumentActions(listOf(action(a, a, 2, 3), action(a, b, 11))))
        result.total shouldBe rub(70)
        result.partial shouldBe false
        result.appliedActions shouldBe 1
    }

    @Test
    fun `same broker identifiers do not authorize a transfer and mismatch drops only affected subtotal`() {
        val trades = listOf(trade(a, 1, 3, -90), trade(a, 2, 1, 50), trade(b, 4, 1, 40))
            .map { it.copy(positionUid = "same", assetUid = "asset", figi = "figi") }
        val result = InstrumentHistory.reconcile(snapshot(b to 1), trades + independent, known)
        result.total shouldBe rub(10)
        result.unmatched.toSet() shouldBe setOf(a, b)
        result.partial shouldBe true
        result.candidates shouldBe setOf(a, b)
    }

    @Test
    fun `missing trades and unclassified operations never disappear as confirmed zero`() {
        val unknown = InstrumentUid("unknown")
        val trades = listOf(trade(unknown, 1, 3, -90), trade(null, 3, 1, -20),
            trade(null, 4, 1, -50).copy(instrumentKind = "INSTRUMENT_TYPE_BOND"))
        val result = InstrumentHistory.reconcile(snapshot(a to 2), trades, known)
        result.unmatched.toSet() shouldBe setOf(a, unknown)
        result.missingUidCount shouldBe 1
        result.partial shouldBe true
        InstrumentHistory.reconcile(snapshot().copy(operationsSynced = false), independent, known).unavailable shouldBe true
        InstrumentHistory.reconcile(snapshot(), independent, known, null).unavailable shouldBe true
    }

    @Test
    fun `unknown transfer mixed currency contradictory kinds or invalid payments block a closed position`() {
        val purchase = trade(a, 1, 1, -30)
        val sale = trade(a, 5, 1, 50)
        val unknown = purchase.copy(ts = start.plusSeconds(2), type = OperationType.OTHER, rawType = "UNKNOWN")
        for (history in listOf(listOf(purchase, sale, unknown), listOf(purchase, sale.copy(amount = rub(0))),
            listOf(purchase.copy(amount = Money.of("-30", CurrencyCode.USD)), sale),
            listOf(purchase.copy(instrumentKind = "INSTRUMENT_TYPE_BOND"), sale))) {
            val result = InstrumentHistory.reconcile(snapshot(), history + independent, known)
            result.unmatched shouldBe listOf(a)
            result.total shouldBe rub(10)
        }
    }

    @Test
    fun `contradictory position identifiers on one uid are not a reconciled history`() {
        val trades = listOf(trade(a, 1, 1, -30).copy(positionUid = "first"), trade(a, 2, 1, 50).copy(positionUid = "other"))
        val result = InstrumentHistory.reconcile(snapshot(), trades, known)
        result.unmatched shouldBe listOf(a)
        result.total shouldBe rub(0)
    }

    @Test
    fun `same ISIN is an investigation hint only and never authorizes matching`() {
        val trades = listOf(trade(a, 1, 1, -30), trade(b, 2, 1, 50))
        val result = InstrumentHistory.reconcile(snapshot(), trades, known, isins = mapOf(a to "same", b to "same"))
        result.unmatched.toSet() shouldBe setOf(a, b)
        result.candidates shouldBe setOf(a, b)
        result.total shouldBe rub(0)
    }

    @Test
    fun `ambiguous chains or boundary trades cannot authorize calculation`() {
        val move = action(a, b, 4)
        for (conflict in listOf(action(a, c, 5), action(c, b, 5), action(b, a, 6), action(b, c, 3), move)) {
            shouldThrow<IllegalArgumentException> { InstrumentActions(listOf(move, conflict)) }
        }
        for (bad in listOf(trade(a, 4, 1, -30), trade(a, 5, 1, -30), trade(b, 2, 1, -30))) {
            val result = InstrumentHistory.reconcile(snapshot(b to 1), listOf(bad), known, InstrumentActions(listOf(move)))
            result.partial shouldBe true
        }
    }

    @Test
    fun `reverse split checks whole holding not fractional portions of different FIFO lots`() {
        val events = InstrumentActions(listOf(action(a, a, 4, 1, 3)))
        val trades = listOf(trade(a, 1, 1, -30), trade(a, 2, 5, -200), trade(a, 5, 1, 150))
        val result = InstrumentHistory.reconcile(snapshot(a to 1), trades, known, events)
        // First post-split share consumes one old unit costing 30 and two costing 40 each.
        result.total shouldBe rub(40)
        result.partial shouldBe false
        val closed = InstrumentHistory.reconcile(snapshot(), trades + trade(a, 6, 1, 130), known, events)
        closed.total shouldBe rub(50)
    }

    @Test
    fun `reverse split refuses fractional settlements but accepts whole quantities`() {
        val events = InstrumentActions(listOf(action(a, a, 3, 1, 2)))
        val trades = listOf(trade(a, 1, 4, -80), trade(a, 4, 2, 100))
        InstrumentHistory.reconcile(snapshot(), trades, known, events).total shouldBe rub(20)
        InstrumentHistory.reconcile(snapshot(), listOf(trade(a, 1, 1, -80)), known, events).partial shouldBe true
    }
}
