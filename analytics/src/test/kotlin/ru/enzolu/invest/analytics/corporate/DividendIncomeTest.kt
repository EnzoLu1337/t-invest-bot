package ru.enzolu.invest.analytics.corporate

import io.kotest.matchers.shouldBe
import java.time.Instant
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.time.moscowDate

class DividendIncomeTest {
    private val uid = InstrumentUid("share-a")
    private val latest = snapshotAt("2027-01-25T16:00:00Z")
    private val row = DividendRow(Instant.parse("2026-12-14T00:00:00Z"), Money.of("10", CurrencyCode.RUB),
        lastBuy = Instant.parse("2026-12-11T00:00:00Z"), payment = Instant.parse("2026-12-20T00:00:00Z"))
    private val estimate = Estimate(EstimateBasis.HISTORICAL, Money.of("50", CurrencyCode.RUB))
    private val credit = creditAt("2026-12-16T15:00:00Z")

    @Test
    fun `unanchored quantities cannot promote a coincident credit to a likely match`() {
        val ledger = ownership(listOf(credit))
        val hypothesis = estimate.copy(basis = EstimateBasis.LEDGER_ONLY)
        DividendIncome.reconcile(listOf(row), mapOf(row to hypothesis), ledger)[row] shouldBe Match.UNRESOLVED
        val anchored = estimate.copy(basis = EstimateBasis.RECONSTRUCTED)
        DividendIncome.reconcile(listOf(row), mapOf(row to anchored), ledger)[row] shouldBe Match.LIKELY
    }

    @Test
    fun `one exact credit supports an inferred link`() {
        val ledger = ownership(listOf(credit))
        DividendIncome.reconcile(listOf(row), mapOf(row to estimate), ledger)[row] shouldBe Match.LIKELY
    }

    @Test
    fun `overlapping event without an estimate prevents a link`() {
        val another = row.copy(at = row.at.plusSeconds(86400), amount = null)
        val ledger = ownership(listOf(credit))
        val result = DividendIncome.reconcile(listOf(row, another), mapOf(row to estimate), ledger)

        result shouldBe mapOf(row to Match.UNRESOLVED, another to Match.UNRESOLVED)
    }

    @Test
    fun `known different amounts do not break a date tie`() {
        val another = row.copy(at = row.at.plusSeconds(86400), amount = Money.of("20", CurrencyCode.RUB))
        val different = estimate.copy(amount = Money.of("100", CurrencyCode.RUB))
        DividendIncome.reconcile(listOf(row, another), mapOf(row to estimate, another to different), ownership(listOf(credit)))
            .values.toList() shouldBe listOf(Match.UNRESOLVED, Match.UNRESOLVED)
    }

    @Test
    fun `amount matching requires one positive credit rather than summing splits`() {
        val first = credit.copy(amount = Money.of("30", CurrencyCode.RUB))
        val second = credit.copy(brokerOpId = "other-credit", amount = Money.of("20", CurrencyCode.RUB))
        match(listOf(first, second)) shouldBe Match.UNRESOLVED
        match(listOf(first)) shouldBe Match.UNRESOLVED
        match(listOf(credit, second)) shouldBe Match.UNRESOLVED
        match(listOf(credit.copy(amount = Money.of("-50", CurrencyCode.RUB)))) shouldBe Match.NO_LINK
    }

    @Test
    fun `account UID and operation state isolate eligible credits`() {
        val unrelated = listOf(
            credit.copy(accountId = 2, instrumentUid = null),
            credit.copy(instrumentUid = InstrumentUid("share-b")),
            credit.copy(state = OperationState.CANCELED),
            credit.copy(state = OperationState.PROGRESS),
            credit.copy(type = OperationType.COUPON),
            credit.copy(rawType = "OPERATION_TYPE_DIVIDEND_TRANSFER"),
        )
        match(unrelated) shouldBe Match.NO_LINK
        match(unrelated + credit) shouldBe Match.LIKELY
    }

    @Test
    fun `unknown UID can invalidate a link but cannot receive one`() {
        val unknown = credit.copy(brokerOpId = "unknown-instrument", instrumentUid = null)
        match(listOf(unknown)) shouldBe Match.UNRESOLVED
        match(listOf(unknown, credit)) shouldBe Match.UNRESOLVED
        DividendIncome.booked(latest.copy(takenAt = credit.ts, tradingDate = credit.ts.moscowDate()), listOf(unknown),
            credit.ts) shouldBe listOf(unknown)
    }

    @Test
    fun `equal nominal money in a different currency cannot be linked`() {
        match(listOf(credit.copy(amount = Money.of("50", CurrencyCode.USD)))) shouldBe Match.UNRESOLVED
    }

    @Test
    fun `a different currency credit does not compete with the exact credit`() {
        val foreign = credit.copy(brokerOpId = "foreign-credit", amount = Money.of("50", CurrencyCode.USD))
        match(listOf(foreign, credit)) shouldBe Match.LIKELY
    }

    @Test
    fun `an overlapping event with incompatible currency cannot take a compatible credit`() {
        val foreign = row.copy(at = row.at.plusSeconds(86400), amount = Money.of("10", CurrencyCode.USD))
        val result = DividendIncome.reconcile(listOf(row, foreign), mapOf(row to estimate), ownership(listOf(credit)))

        result shouldBe mapOf(row to Match.LIKELY, foreign to Match.UNRESOLVED)
    }

    @Test
    fun `reconciliation window has inclusive Moscow date boundaries`() {
        match(listOf(creditAt("2026-12-13T20:59:59Z"))) shouldBe Match.NO_LINK
        match(listOf(creditAt("2026-12-13T21:00:00Z"))) shouldBe Match.LIKELY
        match(listOf(creditAt("2027-01-19T20:59:59Z"))) shouldBe Match.LIKELY
        match(listOf(creditAt("2027-01-19T21:00:00Z"))) shouldBe Match.NO_LINK

        val earlyRecord = row.copy(at = Instant.parse("2026-12-12T00:00:00Z"))
        match(listOf(creditAt("2026-12-12T20:59:59Z")), earlyRecord) shouldBe Match.NO_LINK
        match(listOf(creditAt("2026-12-12T21:00:00Z")), earlyRecord) shouldBe Match.LIKELY
    }

    @Test
    fun `an event without a payment date stays undated and can still be a competitor`() {
        val undated = row.copy(at = row.at.plusSeconds(86400), payment = null)
        val ledger = ownership(listOf(credit))
        match(listOf(credit), undated) shouldBe Match.UNRESOLVED
        DividendIncome.reconcile(listOf(row, undated), mapOf(row to estimate), ledger)[row] shouldBe Match.UNRESOLVED

        val later = undated.copy(at = Instant.parse("2026-12-17T00:00:00Z"))
        DividendIncome.reconcile(listOf(row, later), mapOf(row to estimate), ledger)[row] shouldBe Match.LIKELY
    }

    @Test
    fun `only a synced coherent snapshot covers credits through its exact timestamp`() {
        val synced = snapshotAt("2026-12-16T15:00:00Z")
        match(listOf(credit), snapshot = synced) shouldBe Match.LIKELY
        match(listOf(credit), snapshot = synced.copy(takenAt = credit.ts.minusNanos(1))) shouldBe Match.NO_LINK
        match(listOf(credit), snapshot = synced.copy(operationsSynced = false)) shouldBe Match.UNRESOLVED
        match(listOf(credit), snapshot = synced.copy(tradingDate = synced.tradingDate.minusDays(1))) shouldBe Match.UNRESOLVED
    }

    @Test
    fun `synced current coverage has no link for a future payment window`() {
        val current = snapshotAt("2026-12-13T16:00:00Z")
        match(emptyList(), snapshot = current) shouldBe Match.NO_LINK
        match(emptyList(), snapshot = current.copy(operationsSynced = false)) shouldBe Match.UNRESOLVED
    }

    @Test
    fun `booked YTD preserves signed credits and distinguishes currencies without a calendar`() {
        val asOf = Instant.parse("2026-01-02T12:00:00Z")
        val snapshot = snapshotAt("2026-01-02T11:00:00Z").copy(operationsSynced = false)
        val first = creditAt("2025-12-31T21:00:00Z")
        val adjustment = creditAt("2026-01-01T11:00:00Z").copy(amount = Money.of("-7", CurrencyCode.RUB))
        val coupon = creditAt("2026-01-02T11:00:00Z").copy(type = OperationType.COUPON,
            amount = Money.of("-9", CurrencyCode.USD), instrumentUid = null)
        val ignored = listOf(
            first.copy(ts = first.ts.minusNanos(1)),
            first.copy(accountId = 2),
            first.copy(type = OperationType.TAX),
            first.copy(type = OperationType.REPAYMENT),
            first.copy(type = OperationType.AMORTIZATION),
            first.copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_DIVIDEND_TRANSFER"),
            first.copy(state = OperationState.PROGRESS),
            first.copy(state = OperationState.CANCELED),
            coupon.copy(ts = coupon.ts.plusNanos(1)),
        )
        val booked = DividendIncome.booked(snapshot, listOf(first, adjustment, coupon) + ignored, asOf)
        booked shouldBe listOf(first, adjustment, coupon)

        val totals = DividendIncome.totals(booked)
        totals.keys shouldBe setOf(CurrencyCode.RUB, CurrencyCode.USD)
        totals.getValue(CurrencyCode.RUB).dividends shouldBe Money.of("43", CurrencyCode.RUB)
        totals.getValue(CurrencyCode.RUB).coupons shouldBe Money.zero(CurrencyCode.RUB)
        totals.getValue(CurrencyCode.USD).coupons shouldBe Money.of("-9", CurrencyCode.USD)
    }

    @Test
    fun `booked clips a future snapshot to as-of in the current Moscow year`() {
        val asOf = Instant.parse("2025-12-31T21:00:00Z")
        val first = creditAt("2025-12-31T21:00:00Z")
        val previous = first.copy(ts = asOf.minusNanos(1))
        val future = first.copy(ts = asOf.plusNanos(1))

        DividendIncome.booked(latest, listOf(previous, first, future), asOf) shouldBe listOf(first)
        DividendIncome.booked(snapshotAt("2025-12-31T20:59:59Z"), listOf(previous, first), asOf) shouldBe emptyList<Operation>()
    }

    private fun match(operations: List<Operation>, event: DividendRow = row, snapshot: PortfolioSnapshot = latest): Match? =
        DividendIncome.reconcile(listOf(event), mapOf(event to estimate), ownership(operations, snapshot))[event]

    private fun ownership(operations: List<Operation>, snapshot: PortfolioSnapshot = latest) =
        Ownership(uid, snapshot, emptyList(), emptyMap(), operations)

    private fun creditAt(at: String) = Operation(
        brokerOpId = "credit-$at", accountId = 1, parentBrokerOpId = null, ts = Instant.parse(at),
        type = OperationType.DIVIDEND, rawType = "OPERATION_TYPE_DIVIDEND", state = OperationState.EXECUTED,
        instrumentUid = uid, quantity = null, price = null, amount = Money.of("50", CurrencyCode.RUB),
    )

    private fun snapshotAt(at: String): PortfolioSnapshot {
        val takenAt = Instant.parse(at)
        return PortfolioSnapshot(1, takenAt.moscowDate(), takenAt, Money.zero(CurrencyCode.RUB),
            Money.zero(CurrencyCode.RUB), emptyList(), operationsSynced = true)
    }
}
