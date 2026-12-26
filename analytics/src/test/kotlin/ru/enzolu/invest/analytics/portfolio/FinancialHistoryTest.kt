package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.*
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.*
import ru.enzolu.invest.domain.operation.OperationType.*
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.MOSCOW

class FinancialHistoryTest {

    @Test
    fun `later unchanged observations cannot establish ownership before the first observation`() {
        val holding = Position(uid, BigDecimal.ONE, m(110), m(110), null, null, null)
        val now = snapshot.copy(totalValue = m(310), positions = listOf(holding))
        val previous = now.copy(takenAt = start.minusSeconds(86400), tradingDate = date.minusDays(1))
        val day = date.minusDays(7)
        val result = report(listOf(op(INPUT, 200, -864000, id = null)), now,
            listOf(bar(day.minusDays(1), 100), bar(day, 110)), prior = listOf(previous), from = day, through = day)
        val row = result.securities.single()
        row.gap shouldBe ResultGap.HISTORY
        row.net shouldBe null
        result.complete shouldBe false
        result.total(rub) shouldBe null
    }

    @Test
    fun `verified bracketing observations support unchanged quantity unless interrupted by an unknown movement`() {
        val holding = Position(uid, BigDecimal.ONE, m(110), m(110), null, null, null)
        val now = snapshot.copy(totalValue = m(310), positions = listOf(holding))
        val previous = now.copy(takenAt = start.minusSeconds(3 * 86400), tradingDate = date.minusDays(3))
        val day = date.minusDays(1)
        val deposit = op(INPUT, 200, -864000, id = null)
        fun calculate(vararg extra: Operation) = report(listOf(deposit) + extra, now,
            listOf(bar(day.minusDays(1), 100), bar(day, 110)), prior = listOf(previous), from = day, through = day)
        calculate().securities.single().net shouldBe m(10)
        calculate(op(OTHER, 0, -150000, id = null)).securities.single().net shouldBe null
        calculate(op(OTHER, 0, -150000)).securities.single().net shouldBe null
        calculate(op(BUY, -100, -500000, 1)).securities.single().net shouldBe m(10)
    }

    private val date = LocalDate.of(2026, 6, 3)
    private val start = date.atStartOfDay(MOSCOW).toInstant()
    private val uid = InstrumentUid("alpha")
    private val second = InstrumentUid("beta")
    private val rub = CurrencyCode.RUB
    private fun m(n: Int) = Money(n.toBigDecimal(), rub)
    private val share = Instrument(uid, "f", "ABC", "TQBR", null, InstrumentType.SHARE, "Test", null,
        1, rub, null, emptySet(), null, start)
    private val snapshot = PortfolioSnapshot(1, date, start.plusSeconds(500), m(200), m(200), emptyList(), operationsSynced = true)
    private fun op(type: OperationType, amount: Int, at: Long = 0, quantity: Int? = null, id: InstrumentUid? = uid,
        raw: String = type.name) = Operation("$type$at", 1, null, start.plusSeconds(at), type, "OPERATION_TYPE_$raw",
        OperationState.EXECUTED, id, quantity?.toBigDecimal(), null, m(amount))
    private fun bar(day: LocalDate, price: Int) = DailyBar("ABC", "TQBR", day, price.toBigDecimal(), QuoteUnit.CURRENCY, null)
    private fun report(ops: List<Operation>, end: PortfolioSnapshot = snapshot, bars: List<DailyBar> = emptyList(),
        actions: InstrumentActions? = InstrumentActions(emptyList()), known: Map<InstrumentUid, Instrument> = mapOf(uid to share),
        prior: List<PortfolioSnapshot> = emptyList(), from: LocalDate = date, through: LocalDate = date) =
        FinancialHistory(end, prior, ops, known, actions, mapOf(uid to bars), bars.map { it.date }.toSet()).period(from, through)

    @Test
    fun `signed payouts separate tax credits fees and unattributed costs and respect Moscow and snapshot boundaries`() {
        val dividend = op(DIVIDEND, 40)
        val rows = listOf(dividend, op(COUPON, 20, 500), op(TAX, -6, raw = "DIVIDEND_TAX"),
            op(TAX, 2, id = null, raw = "TAX_CORRECTION"), op(BROKER_FEE, -1), op(OTHER, -3, raw = "MARGIN_FEE"),
            op(OTHER, -4, raw = "SERVICE_FEE"), op(INPUT, 500), op(OUTPUT, -7), op(OTHER, 100, raw = "INP_MULTI"),
            dividend.copy(ts = start.minusNanos(1)), dividend.copy(ts = snapshot.takenAt.plusNanos(1)),
            dividend.copy(accountId = 2), dividend.copy(rawType = "OPERATION_TYPE_DIVIDEND_TRANSFER"),
            dividend.copy(state = OperationState.CANCELED), dividend.copy(amount = Money.of("4", CurrencyCode.USD)))
        val result = report(rows)
        val cash = result.cash.getValue(rub)
        cash.payouts shouldBe m(60)
        cash.withheld shouldBe m(-6)
        cash.refunded shouldBe m(2)
        cash.fees shouldBe m(-8)
        cash.net shouldBe m(48)
        result.cash.getValue(CurrencyCode.USD).net shouldBe Money.of("4", CurrencyCode.USD)
        result.unassigned.getValue(rub).net shouldBe m(-6)
    }

    @Test
    fun `sale removes prior unrealized growth and keeps costs exactly once even when fully closed`() {
        val sale = op(SELL, 150, 2, 1)
        val rows = listOf(op(BUY, -100, -500, 1), sale, op(DIVIDEND, 12), op(TAX, -2, raw = "DIVIDEND_TAX"),
            op(BROKER_FEE, -1).copy(parentBrokerOpId = sale.brokerOpId), op(OTHER, -3, id = null, raw = "SERVICE_FEE"))
        val result = report(rows, bars = listOf(bar(date.minusDays(1), 130)))
        val line = result.securities.single()
        line.realized shouldBe m(50)
        line.unrealizedChange shouldBe m(-30)
        line.net shouldBe m(29)
        line.quantity shouldBe BigDecimal.ZERO
        result.total(rub) shouldBe m(26)
    }

    @Test
    fun `a sale from flat covered on the same Moscow day realizes FIFO and keeps excess purchases long`() {
        val flat = listOf(op(BUY, -80, -400, 1), op(SELL, 90, -300, 1))
        val sale = op(SELL, 110, 10, 1)
        val cover = op(BUY, -200, 20, 2)
        val end = snapshot.copy(totalValue = m(305), positions = listOf(
            Position(uid, BigDecimal.ONE, m(105), m(105), null, null, null)))
        val result = report(flat + sale + cover, end)
        val row = result.securities.single()
        row.realized shouldBe m(10)
        row.average shouldBe m(100)
        row.unrealizedChange shouldBe m(5)
        result.total(rub) shouldBe m(15)
        report(flat + sale + op(BUY, -115, 20, 1)).total(rub) shouldBe m(-5)
        report(listOf(sale, cover), end).total(rub) shouldBe null
        report(flat + sale.copy(ts = start.minusSeconds(1)) + cover, end).total(rub) shouldBe null
        report(flat + sale + cover.copy(ts = sale.ts), end).total(rub) shouldBe null
        report(flat + sale + cover).total(rub) shouldBe null
        report(flat + sale).total(rub) shouldBe null
    }

    @Test
    fun `split and uid change preserve opening exposure purchases and weighted FIFO basis`() {
        val actions = InstrumentActions(listOf(InstrumentAction(uid, second, start, 2, 1, "test")))
        val end = snapshot.copy(totalValue = m(440), positions = listOf(Position(second, 3.toBigDecimal(), m(240), m(80), null, null, null)))
        val rows = listOf(op(BUY, -100, -200, 1), op(BUY, -60, 10, 1, second))
        val line = report(rows, end, listOf(bar(date.minusDays(1), 120)), actions,
            mapOf(uid to share, second to share.copy(uid = second))).securities.single()
        line.uid shouldBe second
        line.opening shouldBe m(120)
        line.closing shouldBe m(240)
        line.realized shouldBe m(0)
        line.unrealizedChange shouldBe m(60)
        line.net shouldBe m(60)
        line.basis shouldBe m(180)
    }

    @Test
    fun `missing marks never hide booked income or verified sales and cannot produce a ranking`() {
        val ops = listOf(op(BUY, -100, -86400, 1), op(SELL, 80, 1, 1), op(COUPON, 4))
        val result = report(ops)
        result.securities.single().realized shouldBe m(-20)
        result.securities.single().net shouldBe null
        result.cash.getValue(rub).net shouldBe m(4)
        result.total(rub) shouldBe null
        report(ops, end = snapshot.copy(operationsSynced = false)).securities.single().realized shouldBe null
        report(ops, actions = null).securities.single().net shouldBe null
    }

    @Test
    fun `reports a stale quote separately from a missing quote`() {
        val end = snapshot.copy(
            totalValue = m(200),
            positions = listOf(Position(uid, BigDecimal.ONE, m(200), m(200), m(200), null, null)),
        )
        val buy = op(BUY, -100, -900000, 1)

        report(listOf(buy), end = end, bars = listOf(bar(date.minusDays(10), 100)), from = date.minusDays(1), through = date)
            .securities.single().gap shouldBe ResultGap.QUOTE_STALE
        report(listOf(buy), end = end, from = date.minusDays(1), through = date)
            .securities.single().gap shouldBe ResultGap.QUOTE_MISSING
    }

    @Test
    fun `reconstructs account value from cash at snapshot without treating a deposit as profit`() {
        val prior = date.minusDays(1)
        val ops = listOf(op(BUY, -70, -100, 1), op(SELL, 90, 0, 1), op(INPUT, 60))
        val bars = listOf(bar(prior, 60))
        val result = report(ops, bars = bars, from = prior, through = prior)
        result.accountValue shouldBe m(110)
        report(ops, bars = bars).total(rub) shouldBe m(30)
        report(ops + op(OTHER, 5, raw = "UNKNOWN"), bars = bars).total(rub) shouldBe null
        report(ops, bars = bars, end = snapshot.copy(cashObserved = false)).accountValue shouldBe null
    }

    @Test
    fun `a fixed nominal bond includes accrued interest and cannot invent missing accrual`() {
        val bond = share.copy(type = InstrumentType.BOND, classCode = "TQOB", nominal = m(500))
        val bars = listOf(DailyBar("ABC", "TQOB", date.minusDays(1), 98.toBigDecimal(), QuoteUnit.PERCENT_OF_NOMINAL,
            null, 2.toBigDecimal()))
        val position = Position(uid, BigDecimal.ONE, m(495), m(495), null, m(3), null)
        val end = snapshot.copy(totalValue = m(698), positions = listOf(position))
        val ops = listOf(op(BUY, -480, -500, 1), op(COUPON, 5))
        report(ops, end, bars, known = mapOf(uid to bond)).total(rub) shouldBe m(11)
        report(ops, end, bars.map { it.copy(accruedInterest = null) }, known = mapOf(uid to bond)).total(rub) shouldBe null
        report(ops, end, bars, known = mapOf(uid to bond.copy(flags = setOf(BondFlag.AMORTIZING)))).total(rub) shouldBe null
    }

    @Test
    fun `old unidentified closed instruments do not taint a later period but unverified opening positions do`() {
        val old = listOf(op(BUY, -55, -86400, 1, second), op(SELL, 56, -20, 1, second))
        val ops = listOf(op(BUY, -10, 5, 1), op(SELL, 15, 6, 1))
        report(ops + old).total(rub) shouldBe m(5)
        report(ops + old.take(1)).total(rub) shouldBe null
        report(ops + op(OTHER, -10, raw = "UNIDENTIFIED")).total(rub) shouldBe null
    }

    @Test
    fun `no activity before first observation is not a verified zero and stale closes cannot cross a missing session`() {
        val day = date.minusDays(1)
        val ops = listOf(op(BUY, -55, 10, 1), op(SELL, 60, 11, 1))
        report(ops, from = day, through = day).total(rub) shouldBe null
        val earlier = listOf(op(BUY, -55, -200000, 1), op(SELL, 60, 11, 1))
        val history = FinancialHistory(snapshot, emptyList(), earlier, mapOf(uid to share), InstrumentActions(emptyList()),
            mapOf(uid to listOf(bar(date.minusDays(2), 65))), setOf(day, date.minusDays(2)))
        history.period(date, date).total(rub) shouldBe null
    }

    @Test
    fun `past amortization allows unchanged bond between checked snapshots without guessing historical nominal`() {
        val bond = share.copy(type = InstrumentType.BOND, classCode = "TQOB", nominal = m(500))
        val known = mapOf(uid to bond)
        val position = Position(uid, BigDecimal.ONE, m(495), m(495), null, m(3), null)
        val end = snapshot.copy(totalValue = m(698), positions = listOf(position))
        val prior = snapshot.copy(tradingDate = date.minusDays(1), takenAt = start.minusSeconds(1),
            cash = m(195), totalValue = m(687),
            positions = listOf(position.copy(currentPrice = m(490), marketValue = m(490), accruedInterest = m(2))))
        val ops = listOf(op(BUY, -580, -200000, 1), op(AMORTIZATION, 100, -100000), op(COUPON, 5))
        val result = report(ops, end, known = known, prior = listOf(prior))
        result.total(rub) shouldBe m(11)
        result.securities.single().unrealizedChange shouldBe m(6)
        result.securities.single().average shouldBe null
        val older = prior.copy(tradingDate = date.minusDays(2), takenAt = start.minusSeconds(90000))
        val bar = DailyBar("ABC", "TQOB", prior.tradingDate, 98.toBigDecimal(), QuoteUnit.PERCENT_OF_NOMINAL,
            null, 2.toBigDecimal())
        report(ops, end, listOf(bar), known = known, prior = listOf(older)).total(rub) shouldBe null
        val beforePayment = older.copy(cash = m(95), totalValue = m(587))
        val during = listOf(ops.first(), op(AMORTIZATION, 100, -86400), ops.last())
        report(during, end, known = known, prior = listOf(beforePayment, prior), from = date.minusDays(1))
            .total(rub) shouldBe null
        val recovered = FinancialHistory(end, listOf(older), ops, known, InstrumentActions(emptyList()),
            emptyMap(), emptySet(), listOf(prior))
        recovered.period(date, date).total(rub) shouldBe null
    }

    @Test
    fun `repaid principal settles a closed bond without turning principal into income`() {
        val bond = share.copy(type = InstrumentType.BOND, classCode = "TQOB", nominal = m(500))
        val ops = listOf(op(BUY, -480, 1, 1), op(AMORTIZATION, 100, 2), op(REPAYMENT, 400, 3, 1), op(COUPON, 5, 4))
        val result = report(ops, known = mapOf(uid to bond))
        result.cash.getValue(rub).net shouldBe m(5)
        result.securities.single().realized shouldBe m(20)
        result.total(rub) shouldBe m(25)
        report(ops, known = mapOf(uid to share)).total(rub) shouldBe null
    }

    @Test
    fun `bond repayment without quantity stays incomplete instead of assuming full closure`() {
        val bond = share.copy(type = InstrumentType.BOND, classCode = "TQOB", nominal = m(500))
        val ops = listOf(op(BUY, -480, 1, 1), op(REPAYMENT, 400, 3), op(COUPON, 5, 4))

        report(ops, known = mapOf(uid to bond)).total(rub) shouldBe null
    }

    @Test
    fun `no movements since opening uses the verified ending position without inferring a FIFO cost`() {
        val old = listOf(op(SELL, 55, -86400, 1, second), op(SELL, 1, -86400, 1))
        val position = Position(uid, BigDecimal.ONE, m(90), m(90), m(65), null, null)
        val end = snapshot.copy(totalValue = m(290), positions = listOf(position))
        val bars = listOf(bar(date.minusDays(1), 75))
        val previous = end.copy(takenAt = start.minusSeconds(1), tradingDate = date.minusDays(1), totalValue = m(275),
            positions = listOf(position.copy(currentPrice = m(75), marketValue = m(75))))
        val result = report(old, end, bars, prior = listOf(previous))
        result.securities.single().realized shouldBe m(0)
        result.securities.single().average shouldBe null
        result.total(rub) shouldBe m(15)
        report(old, end, bars, prior = listOf(snapshot.copy(takenAt = start.minusSeconds(1), tradingDate = date.minusDays(1))))
            .total(rub) shouldBe null
        report(old + op(OTHER, 5, 2, raw = "INPUT_SECURITIES"), end, bars).total(rub) shouldBe null
    }

    @Test
    fun `checked snapshot marks take precedence for the whole account when no later movement occurred that day`() {
        fun holding(price: Int) = Position(uid, BigDecimal.ONE, m(price), m(price), null, null, null)
        val prior = snapshot.copy(tradingDate = date.minusDays(1), takenAt = start.minusSeconds(15000),
            totalValue = m(280), positions = listOf(holding(80)))
        val current = snapshot.copy(totalValue = m(300), cash = m(210), positions = listOf(holding(90)))
        val ops = listOf(op(BUY, -70, -86400, 1), op(INPUT, 6), op(DIVIDEND, 4))
        val result = report(ops, current, listOf(bar(prior.tradingDate, 99)), prior = listOf(prior))
        result.total(rub) shouldBe m(14)
        result.securities.single().unrealizedChange shouldBe m(10)
        report(ops + op(INPUT, 2, -1), current, prior = listOf(prior)).total(rub) shouldBe null
        report(ops, current, prior = listOf(prior.copy(operationsSynced = false))).total(rub) shouldBe null
        report(ops, current.copy(cash = m(220), totalValue = m(310)), prior = listOf(prior)).total(rub) shouldBe null
    }

    @Test
    fun `unidentified trade or an intraday change on the quote day excludes uncertain returns from rankings`() {
        val ops = listOf(op(BUY, -55, 10, 1), op(SELL, 60, 11, 1))
        report(ops + op(BUY, -51, 12, 1, null)).securities.single().net shouldBe null
        val split = InstrumentActions(listOf(InstrumentAction(uid, uid, start.minusSeconds(60), 2, 1, "test")))
        val before = listOf(op(BUY, -100, -90000, 1), op(SELL, 100, 5, 2))
        report(before, bars = listOf(bar(date.minusDays(1), 100)), actions = split).securities.single().net shouldBe null
    }

    @Test
    fun `unverified movements missing from replay never produce a complete period or historical valuation`() {
        val sale = op(SELL, 90, 12, 1)
        val earlier = snapshot.copy(tradingDate = date.minusDays(1), takenAt = start.minusSeconds(500),
            totalValue = m(300), positions = listOf(Position(uid, BigDecimal.ONE, m(100), m(100), null, null, null)))
        val report = report(listOf(op(DIVIDEND, 2, id = null)), prior = listOf(earlier.copy(cash = m(198), totalValue = m(298))))
        report.total(rub) shouldBe null
        val rows = listOf(op(BUY, -70, -100, 1), sale, op(OTHER, 5, -2, null, null, "UNHANDLED"))
        report(rows, from = date.minusDays(1), through = date.minusDays(1), bars = listOf(bar(date.minusDays(1), 80)))
            .accountValue shouldBe null
        val badCurrency = listOf(op(BUY, -75, 0, 1), op(REPAYMENT, 90, 1).copy(amount = Money.of("5", CurrencyCode.USD)))
        report(badCurrency, known = mapOf(uid to share.copy(type = InstrumentType.BOND, nominal = m(100)))).total(rub) shouldBe null
    }

    @Test
    fun `prior day ignores later trades and current prices but reconciles holdings at latest snapshot`() {
        val prior = date.minusDays(1)
        val ops = listOf(op(BUY, -70, -100, 1), op(SELL, 90, 0, 1), op(DIVIDEND, 27))
        val bars = listOf(bar(prior, 60), bar(date, 88))
        val result = report(ops, bars = bars, from = prior, through = prior)
        result.total(rub) shouldBe m(-10)
        result.securities.single().quantity shouldBe BigDecimal.ONE
        val bad = snapshot.copy(totalValue = m(290), positions = listOf(Position(uid, BigDecimal.ONE, m(90), m(90), null, null, null)))
        report(ops, bad, bars, from = prior, through = prior).total(rub) shouldBe null
    }
    @Test
    fun `signed margin is separate from fees and never ranks a security`() {
        val flows = listOf(
            op(OTHER, 17, 1, id = null, raw = "ACCRUING_VARMARGIN"),
            op(OTHER, -6, 2, raw = "WRITING_OFF_VARMARGIN"),
            op(OTHER, -2, 3, id = null, raw = "MARGIN_FEE"),
            op(OTHER, -12, 4, raw = "ACCRUING_VARMARGIN").copy(state = OperationState.CANCELED),
            op(OTHER, 40, 501, raw = "ACCRUING_VARMARGIN"),
            op(OTHER, 4, 5, raw = "DIVIDEND_TRANSFER"),
        )
        val period = report(flows)
        period.cash.getValue(rub).net shouldBe m(-2)
        period.variationMargin[rub] shouldBe m(11)
        period.total(rub) shouldBe m(9)
        period.securities shouldBe emptyList()
        report(flows + op(OTHER, -4, 4, raw = "OPTION_EXPIRATION")).total(rub) shouldBe null
    }

    @Test
    fun `signed corrections equal timestamps and prior periods are independent across currencies`() {
        val usd = CurrencyCode.USD
        val flows = listOf(
            op(OTHER, -7, -1, raw = "ACCRUING_VARMARGIN"),
            op(OTHER, 6, 0, raw = "WRITING_OFF_VARMARGIN"),
            op(OTHER, -3, 0, raw = "ACCRUING_VARMARGIN").copy(brokerOpId = "second"),
            op(OTHER, 0, 500, raw = "ACCRUING_VARMARGIN").copy(amount = Money.of("8", usd)),
        )
        val previous = date.minusDays(1)
        report(flows, from = previous, through = previous).total(rub) shouldBe m(-7)
        val current = report(flows)
        current.total(rub) shouldBe m(3)
        current.total(usd) shouldBe Money.of("8", usd)
    }

    @Test
    fun `expiry cannot be matched by coincidence with premium delivery or duplicate settlement`() {
        val expiry = op(OTHER, -4, 4, 1, raw = "OPTION_EXPIRATION").copy(instrumentKind = "INSTRUMENT_TYPE_OPTION")
        val premium = op(BUY, -8, 1, 2).copy(instrumentKind = "INSTRUMENT_TYPE_OPTION")
        val delivery = op(SELL, 15, 5, 1, raw = "DELIVERY_SELL")
        val partial = op(SELL, 2, 2, 1)
        val duplicate = expiry.copy(brokerOpId = "another")
        for (extra in listOf(emptyList(), listOf(premium), listOf(premium, delivery), listOf(premium, partial),
            listOf(premium, duplicate, op(OTHER, 4, 5, raw = "ACCRUING_VARMARGIN")))) {
            val current = report(extra + expiry, known = emptyMap())
            current.total(rub) shouldBe null
            current.gap shouldBe ResultGap.MOVEMENT
            current.unresolved.single().category shouldBe "OPTION_EXPIRATION"
            current.unresolved.single().count shouldBe if (duplicate in extra) 2 else 1
        }
        val prior = snapshot.copy(tradingDate = date.minusDays(1), takenAt = start.minusSeconds(1))
        val old = expiry.copy(ts = start.minusSeconds(2))
        report(listOf(old), known = emptyMap(), prior = listOf(prior)).total(rub) shouldBe m(0)
    }

    @Test
    fun `unidentified movements retain grouped dates and safe categories`() {
        val previous = date.minusDays(1)
        val flows = listOf(op(BUY, -12, -3, 1, null), op(SELL, 7, 7, 1, null),
            op(REPAYMENT, 20, 1, id = null), op(OTHER, 14, 2, raw = "PRIVATE_UNKNOWN"))
        val period = report(flows, from = previous)
        period.total(rub) shouldBe null
        period.unresolved shouldBe listOf(
            MovementGap("UNIDENTIFIED_TRADE", previous, date, rub, 2),
            MovementGap("UNIDENTIFIED_PRINCIPAL", date, date, rub, 1),
            MovementGap("OTHER", date, date, rub, 1, uid),
        )
    }
    @Test
    fun `a checked snapshot interval can measure an account despite an unresolved option`() {
        val prior = snapshot.copy(tradingDate = date.minusDays(1), takenAt = start.minusSeconds(15000),
            cash = m(214), totalValue = m(214))
        val ops = listOf(op(OUTPUT, -10, 0), op(OTHER, -4, 1, raw = "OPTION_EXPIRATION"))
        val period = report(ops, prior = listOf(prior))
        period.total(rub) shouldBe null
        period.snapshotResult shouldBe m(-4)
        period.complete shouldBe false
        report(ops).snapshotResult shouldBe null
        report(ops, prior = listOf(prior.copy(operationsSynced = false))).snapshotResult shouldBe null
        report(ops, prior = listOf(prior.copy(accountId = 2))).snapshotResult shouldBe null
        report(ops, prior = listOf(prior, prior)).snapshotResult shouldBe null
        report(ops + op(INPUT, 1, -1), prior = listOf(prior)).snapshotResult shouldBe null
        report(ops + op(INPUT, 1, 501), prior = listOf(prior)).snapshotResult shouldBe null
        report(ops + op(INPUT, 1, 2), prior = listOf(prior)).snapshotResult shouldBe null
        report(ops + op(OTHER, 0, 3, raw = "UNIDENTIFIED"), prior = listOf(prior)).snapshotResult shouldBe null
        report(ops + op(INPUT, 0, 3).copy(amount = Money.of("1", CurrencyCode.USD)),
            prior = listOf(prior)).snapshotResult shouldBe null
        FinancialHistory(snapshot, emptyList(), ops, emptyMap(), InstrumentActions(emptyList()), emptyMap(),
            emptySet(), listOf(prior)).period(date, date).snapshotResult shouldBe null
    }
    @Test
    fun `missing boundaries transfers or incompatible currencies cannot become zero`() {
        snapshotResult(null, m(117), m(10)) shouldBe null
        snapshotResult(m(100), m(117), m(10)) shouldBe m(7)
        snapshotResult(m(100), m(97), m(-10)) shouldBe m(7)
        snapshotResult(m(100), m(97), null) shouldBe null
        snapshotResult(m(100), Money.of("97", CurrencyCode.USD), m(-10)) shouldBe null
        val period = FinancialPeriod(emptyMap(), emptyMap(), emptyList(), null, null, setOf(rub), null, null,
            snapshotResult = m(7))
        period.reconciliationMismatch shouldBe true
        period.total(rub) shouldBe null
        period.complete shouldBe false
    }
    @Test
    fun `the latest verified suggestion can precede a later unidentified movement`() {
        val holding = Position(uid, BigDecimal.ONE, m(100), m(100), null, null, null)
        val latest = snapshot.copy(totalValue = m(300), positions = listOf(holding))
        fun previous(days: Long) = latest.copy(tradingDate = date.minusDays(days),
            takenAt = latest.takenAt.minusSeconds(86400 * days))
        val operations = listOf(op(BUY, -100, -500000, 1), op(OTHER, 0, 0, id = null))
        val history = FinancialHistory(latest, listOf(previous(3), previous(2), previous(1)), operations,
            mapOf(uid to share), InstrumentActions(emptyList()), emptyMap(), emptySet())
        history.period(date.minusDays(2), date).complete shouldBe false
        val yesterday = date.minusDays(1)
        history.latestVerifiedInterval(date.minusDays(2), date) shouldBe VerifiedInterval(yesterday, yesterday)
        history.latestVerifiedInterval(date, date) shouldBe null
    }

    @Test
    fun `a requested start before the first operation needs an opening observation`() {
        val margin = op(OTHER, 5, 1, raw = "ACCRUING_VARMARGIN")
        val partial = report(listOf(margin), from = date.minusDays(3))
        partial.complete shouldBe false
        partial.total(rub) shouldBe null
        partial.knownSubtotal(rub) shouldBe m(5)
        report(listOf(margin)).total(rub) shouldBe m(5)
    }
}
