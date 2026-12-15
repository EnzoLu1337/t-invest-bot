package ru.enzolu.invest.analytics.corporate

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset.UTC
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.NullSource
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.market.CorporateCheck
import ru.enzolu.invest.domain.market.CorporateKey
import ru.enzolu.invest.domain.market.CorporateKind
import ru.enzolu.invest.domain.market.DailyBar
import ru.enzolu.invest.domain.market.DividendRow
import ru.enzolu.invest.domain.market.EventWindow
import ru.enzolu.invest.domain.market.QuoteUnit
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.time.moscowDate

class DividendMathTest {
    private val share = Instrument(
        uid = InstrumentUid("share-a"), figi = "figi-a", ticker = "EXAMPLE", classCode = "TQBR", isin = null,
        type = InstrumentType.SHARE, name = "Example", sector = null, lot = 10, currency = CurrencyCode.RUB,
        nominal = null, flags = emptySet(), emitterId = null, updatedAt = Instant.EPOCH, shareType = ShareType.COMMON,
    )
    private val checkedAt = Instant.parse("2026-12-13T16:09:00Z")
    private val start = DailyBar("EXAMPLE", "TQBR", LocalDate.parse("2026-12-10"), BigDecimal("100"), QuoteUnit.CURRENCY, null)
    private val end = start.copy(date = LocalDate.parse("2026-12-11"), close = BigDecimal("89"))
    private val row = DividendRow(
        Instant.parse("2026-12-13T00:00:00Z"), Money.of("10", CurrencyCode.RUB),
        lastBuy = Instant.parse("2026-12-10T00:00:00Z"), type = "Regular Cash", close = Money.of("100", CurrencyCode.RUB),
    )

    @Test
    fun `comparison adds the stated amount rather than returning the raw price move`() {
        DividendMath.comparison(BigDecimal("100"), BigDecimal("89"), BigDecimal("10")) shouldBe Ratio.ofPercent("-1")
    }

    @ParameterizedTest
    @EnumSource(names = ["COMMON", "PREFERRED"])
    fun `adjacent closes after last buy support the comparison with a Sunday record date`(shareType: ShareType) {
        val eligible = share.copy(shareType = shareType)
        DividendMath.adjusted(eligible, history(row), start, end) shouldBe Ratio.ofPercent("-1")
        DividendMath.adjusted(eligible, history(row.copy(type = "", close = null)), start, end) shouldBe Ratio.ofPercent("-1")
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = ShareType::class, names = ["COMMON", "PREFERRED"], mode = EnumSource.Mode.EXCLUDE)
    fun `price comparison excludes unsupported or unclassified TQBR RUB shares`(shareType: ShareType?) {
        DividendMath.adjusted(share.copy(shareType = shareType), history(row), start, end) shouldBe null
    }

    @Test
    fun `price comparison requires the exact share UID and RUB currency series`() {
        val current = history(row)
        DividendMath.adjusted(share.copy(uid = InstrumentUid("share-b")), current, start, end) shouldBe null
        DividendMath.adjusted(share.copy(classCode = "SPBRU"), current, start, end) shouldBe null
        DividendMath.adjusted(share.copy(type = InstrumentType.ETF), current, start, end) shouldBe null
        DividendMath.adjusted(share.copy(currency = CurrencyCode.USD), current, start, end) shouldBe null
        DividendMath.adjusted(share, current, start, end.copy(secid = "EXAMPLEP")) shouldBe null
        DividendMath.adjusted(share, current, start, end.copy(board = "SPBRU")) shouldBe null
        DividendMath.adjusted(share, current, start, end.copy(unit = QuoteUnit.POINTS)) shouldBe null
    }

    @Test
    fun `price comparison does not bridge gaps or use crossed calendar labels`() {
        DividendMath.adjusted(share, history(row), start, end.copy(date = LocalDate.parse("2026-12-14"))) shouldBe null
        DividendMath.adjusted(share, history(row.copy(at = start.date.atStartOfDay(UTC).toInstant())),
            start, end) shouldBe null
        val crossed = row.copy(lastBuy = Instant.parse("2026-12-10T21:00:00Z"))
        DividendMath.adjusted(share, history(crossed), start, end) shouldBe null
        val reversedPayment = row.copy(payment = Instant.parse("2026-12-12T00:00:00Z"))
        DividendMath.adjusted(share, history(reversedPayment), start, end) shouldBe null
    }

    @Test
    fun `provider close must agree without substituting it for an observed close`() {
        for (close in listOf(Money.of("101", CurrencyCode.RUB), Money.of("100", CurrencyCode.USD))) {
            DividendMath.adjusted(share, history(row.copy(close = close)), start, end) shouldBe null
        }
    }

    @Test
    fun `price comparison skips stale or unusable cash terms`() {
        val stale = history(row, asOf = checkedAt.plus(Duration.ofHours(36)))
        DividendMath.adjusted(share, stale, start, end) shouldBe null
        for (terms in listOf(row.copy(type = "Return of Capital"), row.copy(type = "Cancelled"),
            row.copy(amount = Money.zero(CurrencyCode.RUB)), row.copy(amount = Money.of("10", CurrencyCode.USD)))) {
            DividendMath.adjusted(share, history(terms), start, end) shouldBe null
        }
    }

    @Test
    fun `competing observed terms and split markers prevent a spurious comparison`() {
        val another = row.copy(at = Instant.parse("2026-12-14T00:00:00Z"))
        DividendMath.adjusted(share, history(row, another), start, end) shouldBe null
        DividendMath.adjusted(share, history(row, another, another.copy(amount = Money.of("11", CurrencyCode.RUB))),
            start, end) shouldBe null
        val split = DividendRow(Instant.parse("2026-12-11T00:00:00Z"), null, type = "Stock Split")
        DividendMath.adjusted(share, history(row, split), start, end) shouldBe null
    }

    @Test
    fun `a competing last-buy label crossing Moscow midnight cannot make a comparison unique`() {
        val crossed = row.copy(at = Instant.parse("2026-12-14T00:00:00Z"), lastBuy = Instant.parse("2026-12-09T21:00:00Z"))
        DividendMath.adjusted(share, history(row, crossed), start, end) shouldBe null
    }

    @Test
    fun `a disputed payment date does not erase an otherwise usable comparison`() {
        val disputed = row.copy(payment = Instant.parse("2026-12-14T21:00:00Z"))
        val current = history(disputed)
        current.active shouldBe listOf(disputed.copy(payment = null))
        current.reference shouldBe listOf(disputed)
        DividendMath.adjusted(share, current, start, end) shouldBe Ratio.ofPercent("-1")
    }

    @ParameterizedTest
    @EnumSource(names = ["COMMON", "PREFERRED"])
    fun `estimate retains the exact dated holding after a later sale`(shareType: ShareType) {
        val ledger = ownership(operations = listOf(movement("2026-12-15T12:00:00Z", OperationType.SELL)))
            .copy(known = mapOf(share.uid to share.copy(shareType = shareType)))

        val estimate = DividendMath.estimate(ownershipRow, ledger, afterSync)
        estimate.amount shouldBe Money.of("50", CurrencyCode.RUB)
        estimate.basis shouldBe EstimateBasis.HISTORICAL
        estimate.pieces shouldBe BigDecimal("5")
        estimate.observedAt shouldBe historical.takenAt
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = ShareType::class, names = ["COMMON", "PREFERRED"], mode = EnumSource.Mode.EXCLUDE)
    fun `account estimate excludes unsupported or unclassified TQBR RUB shares`(shareType: ShareType?) {
        val known = mapOf(share.uid to share.copy(shareType = shareType))
        DividendMath.estimate(ownershipRow, ownership().copy(known = known), afterSync) shouldBe Estimate(EstimateBasis.TERMS)
    }

    @Test
    fun `estimate rejects a same-day buy even after the historical snapshot`() {
        val buy = movement("2026-12-14T20:59:59Z", OperationType.BUY)
        val estimate = DividendMath.estimate(ownershipRow, ownership(operations = listOf(buy)), afterSync)
        estimate.amount shouldBe null
        estimate.basis shouldBe EstimateBasis.MOVEMENT
    }

    @Test
    fun `estimate rejects a same-day round trip even with unchanged holdings`() {
        val buy = movement("2026-12-13T21:00:00Z", OperationType.BUY)
        val sale = movement("2026-12-14T19:00:00Z", OperationType.SELL)
        DividendMath.estimate(ownershipRow, ownership(operations = listOf(buy, sale)), afterSync) shouldBe
            Estimate(EstimateBasis.MOVEMENT)
    }

    @Test
    fun `estimate does not reconstruct missing ownership from a later repurchase`() {
        val repurchase = movement("2026-12-15T12:00:00Z", OperationType.BUY)
        val current = latest.copy(positions = historical.positions, cash = historical.cash, totalValue = historical.totalValue)
        val ledger = ownership(latest = current, prior = emptyList(), operations = listOf(repurchase))

        DividendMath.estimate(ownershipRow, ledger, afterSync) shouldBe Estimate(EstimateBasis.MISSING_SNAPSHOT)
        DividendMath.estimate(ownershipRow, ledger.copy(prior = listOf(historical.copy(
            positions = emptyList(), totalValue = historical.cash,
        ))), afterSync).amount shouldBe null
    }

    @Test
    fun `estimate ignores movements outside the Moscow day and known unrelated operations`() {
        val buy = movement("2026-12-14T20:00:00Z", OperationType.BUY)
        val harmless = listOf(
            buy.copy(accountId = 2, instrumentUid = null),
            buy.copy(instrumentUid = InstrumentUid("share-b")),
            buy.copy(state = OperationState.PROGRESS),
            buy.copy(ts = Instant.parse("2026-12-14T21:00:00Z")),
            buy.copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_INP_MULTI", instrumentUid = null),
            buy.copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_OUT_MULTI", instrumentUid = null),
        )

        DividendMath.estimate(ownershipRow, ownership(operations = harmless), afterSync).amount shouldBe
            Money.of("50", CurrencyCode.RUB)
    }

    @Test
    fun `estimate blocks unresolved movements instead of guessing cash`() {
        val buy = movement("2026-12-14T19:00:00Z", OperationType.BUY)
        val uncertain = listOf(
            buy.copy(instrumentUid = null),
            buy.copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_INPUT_SECURITIES", instrumentUid = null),
            buy.copy(type = OperationType.OTHER, rawType = "UNRECOGNIZED:1234", quantity = null),
        )
        for (op in uncertain) {
            DividendMath.estimate(ownershipRow, ownership(operations = listOf(op)), afterSync) shouldBe
                Estimate(EstimateBasis.MOVEMENT)
        }
    }

    @Test
    fun `historical estimate requires reliable endpoints from the same account`() {
        val badPast = listOf(
            historical.copy(accountId = 2) to EstimateBasis.MISSING_SNAPSHOT,
            historical.copy(takenAt = historical.takenAt.minusNanos(1)) to EstimateBasis.INCOMPLETE,
            historical.copy(takenAt = historical.takenAt.plusSeconds(24 * 3600)) to EstimateBasis.INCOMPLETE,
            historical.copy(cashObserved = false) to EstimateBasis.INCOMPLETE,
            historical.copy(operationsSynced = false) to EstimateBasis.INCOMPLETE,
            historical.copy(totalValue = Money.of("999", CurrencyCode.RUB)) to EstimateBasis.INCOMPLETE,
        )
        for ((snapshot, basis) in badPast) {
            DividendMath.estimate(ownershipRow, ownership(prior = listOf(snapshot)), afterSync) shouldBe Estimate(basis)
        }
        val badLatest = listOf(
            latest.copy(takenAt = afterSync.plusNanos(1)),
            latest.copy(operationsSynced = false),
            latest.copy(takenAt = historical.takenAt, tradingDate = historical.tradingDate),
            latest.copy(totalValueObserved = false),
            latest.copy(totalValue = Money.of("999", CurrencyCode.RUB)),
        )
        for (snapshot in badLatest) {
            DividendMath.estimate(ownershipRow, ownership(latest = snapshot), afterSync) shouldBe Estimate(EstimateBasis.INCOMPLETE)
        }
    }

    @Test
    fun `estimate uses only one positive whole-share holding`() {
        val five = historical.positions.single()
        for (positions in listOf(listOf(five.copy(quantity = BigDecimal("5.5"))),
            listOf(five.copy(quantity = BigDecimal("-5"))), listOf(five.copy(quantity = BigDecimal.ZERO)),
            listOf(five, five.copy(quantity = BigDecimal.ONE, marketValue = Money.zero(CurrencyCode.RUB))))) {
            val snapshot = historical.copy(positions = positions)
            DividendMath.estimate(ownershipRow, ownership(prior = listOf(snapshot)), afterSync) shouldBe
                Estimate(EstimateBasis.INCOMPLETE)
        }
    }

    @Test
    fun `before cutoff a same-day snapshot supports only a retain scenario`() {
        val intraday = historical.copy(takenAt = historical.takenAt.minusSeconds(3600), operationsSynced = false)
        val ledger = ownership(latest = intraday, prior = emptyList())
        DividendMath.estimate(ownershipRow, ledger, intraday.takenAt) shouldBe
            Estimate(EstimateBasis.RETAIN, Money.of("50", CurrencyCode.RUB), BigDecimal("5"), intraday.takenAt)
        DividendMath.estimate(ownershipRow, ledger.copy(latest = intraday.copy(cashObserved = false)),
            intraday.takenAt) shouldBe Estimate(EstimateBasis.INCOMPLETE)
        val previous = intraday.copy(tradingDate = intraday.tradingDate.minusDays(1),
            takenAt = intraday.takenAt.minusSeconds(86400))
        DividendMath.estimate(ownershipRow, ledger.copy(latest = previous), intraday.takenAt) shouldBe
            Estimate(EstimateBasis.MISSING_SNAPSHOT)
    }

    @Test
    fun `personal estimate requires coherent supported terms and preserves undated payment`() {
        val ledger = ownership()
        val invalid = listOf(
            ownershipRow.copy(type = "Daily Accrual"), ownershipRow.copy(type = "Cancelled"),
            ownershipRow.copy(amount = null), ownershipRow.copy(amount = Money.zero(CurrencyCode.RUB)),
            ownershipRow.copy(amount = Money.of("10", CurrencyCode.CNY)), ownershipRow.copy(lastBuy = null),
            ownershipRow.copy(lastBuy = Instant.parse("2026-12-22T00:00:00Z")),
            ownershipRow.copy(at = Instant.parse("2026-12-20T21:00:00Z")),
            ownershipRow.copy(lastBuy = Instant.parse("2026-12-14T21:00:00Z")),
        )
        for (terms in invalid) {
            DividendMath.estimate(terms, ledger, afterSync) shouldBe Estimate(EstimateBasis.TERMS)
        }
        DividendMath.estimate(ownershipRow, ledger.copy(known = mapOf(share.uid to share.copy(classCode = "SPBRU"))),
            afterSync) shouldBe Estimate(EstimateBasis.TERMS)
        DividendMath.estimate(ownershipRow.copy(payment = null), ledger, afterSync).amount shouldBe
            Money.of("50", CurrencyCode.RUB)
    }

    private fun history(vararg rows: DividendRow, asOf: Instant = checkedAt): EventHistory {
        val check = CorporateCheck(
            CorporateKey(share.uid, CorporateKind.DIVIDEND),
            EventWindow.of(checkedAt.atOffset(UTC).toLocalDate(), CorporateKind.DIVIDEND),
            checkedAt, checkedAt, rows.toList(),
        )
        return EventHistory.of(listOf(check), asOf)
    }

    @Test
    fun `missing last buy snapshot uses earlier holdings and later sale without reversing current balance`() {
        val anchor = historical.copy(tradingDate = LocalDate.parse("2026-12-11"), takenAt = Instant.parse("2026-12-11T16:00:00Z"))
        val sale = movement("2026-12-14T21:00:00Z", OperationType.SELL)
        val fee = sale.copy(ts = historical.takenAt, instrumentUid = null, type = OperationType.OTHER,
            rawType = "OPERATION_TYPE_SERVICE_FEE", quantity = null)
        val ledger = ownership(prior = listOf(anchor), operations = listOf(sale, fee))
        val result = DividendMath.estimate(ownershipRow, ledger, afterSync)
        result.amount shouldBe Money.of("50", CurrencyCode.RUB)
        result.pieces shouldBe BigDecimal("5")
        result.observedAt shouldBe null
        result.basis.name shouldBe "RECONSTRUCTED"
        for (at in listOf("2026-12-13T21:00:00Z", "2026-12-14T20:59:59.999999999Z")) {
            DividendMath.estimate(ownershipRow, ledger.copy(operations = listOf(sale.copy(ts = Instant.parse(at)))), afterSync)
                .basis shouldBe EstimateBasis.MOVEMENT
        }
        DividendMath.estimate(ownershipRow, ledger.copy(operations = emptyList()), afterSync).amount shouldBe null
        DividendMath.estimate(ownershipRow, ledger.copy(prior = listOf(anchor, historical.copy(operationsSynced = false))), afterSync)
            .amount shouldBe null
    }

    @Test
    fun `legacy scenario requires an independent purchase and agreement with every old holding`() {
        val at = Instant.parse("2026-12-11T16:00:00Z")
        val old = historical.copy(tradingDate = at.moscowDate(), takenAt = at, operationsSynced = false,
            cashObserved = false, totalValueObserved = false)
        val flags = ru.enzolu.invest.domain.port.SnapshotFlags(historical.takenAt, historical.takenAt)
        val buy = movement("2026-12-09T12:00:00Z", OperationType.BUY)
        val sale = movement("2026-12-15T10:00:00Z", OperationType.SELL)
        val ledger = ownership(prior = listOf(old), operations = listOf(buy, sale)).copy(fullLedger = true)
        fun scenario(input: Ownership) = DividendMath.legacyScenario(ownershipRow, input, afterSync, flags)
        scenario(ledger)?.pieces shouldBe BigDecimal("5")
        DividendMath.estimate(ownershipRow, ledger, afterSync) shouldBe Estimate(EstimateBasis.INCOMPLETE)
        scenario(ledger.copy(fullLedger = false)) shouldBe null
        scenario(ledger.copy(operations = listOf(sale))) shouldBe null
        scenario(ledger.copy(operations = listOf(buy, sale, sale.copy(ts = historical.takenAt, instrumentUid = null)))) shouldBe null
        scenario(ledger.copy(prior = listOf(old.copy(cash = Money.of("1", CurrencyCode.USD))))) shouldBe null
        scenario(ledger.copy(prior = listOf(old, historical.copy(operationsSynced = false)))) shouldBe null
        scenario(ledger.copy(prior = listOf(old.copy(positions = emptyList(), totalValue = old.cash)))) shouldBe null
        scenario(ledger.copy(latest = latest.copy(operationsSynced = false))) shouldBe null
        scenario(ledger.copy(actions = null)) shouldBe null
    }

    @Test
    fun `unchecked earlier total cannot establish zero holdings for replay`() {
        val at = Instant.parse("2026-12-11T16:00:00Z")
        val anchor = latest.copy(tradingDate = at.moscowDate(), takenAt = at)
        val buy = movement("2026-12-12T10:00:00Z", OperationType.BUY)
        val current = latest.copy(positions = historical.positions, cash = historical.cash)
        val ledger = ownership(current, listOf(anchor), listOf(buy)).copy(fullLedger = true)
        val (unchecked, known) = withUncheckedTotal(anchor)

        DividendMath.estimate(ownershipRow, ledger, afterSync).basis shouldBe EstimateBasis.RECONSTRUCTED
        DividendMath.estimate(ownershipRow, ledger.copy(prior = listOf(unchecked), known = known), afterSync) shouldBe
            Estimate(EstimateBasis.INCOMPLETE)
    }

    @Test
    fun `unchecked later snapshot does not hide an earlier verified anchor`() {
        val at = Instant.parse("2026-12-10T16:00:00Z")
        val anchor = historical.copy(tradingDate = at.moscowDate(), takenAt = at)
        val uncheckedAt = Instant.parse("2026-12-11T16:00:00Z")
        val (unchecked, known) = withUncheckedTotal(latest.copy(tradingDate = uncheckedAt.moscowDate(), takenAt = uncheckedAt))
        val sale = movement("2026-12-15T10:00:00Z", OperationType.SELL)
        val ledger = ownership(prior = listOf(anchor, unchecked), operations = listOf(sale)).copy(known = known)

        val result = DividendMath.estimate(ownershipRow, ledger, afterSync)
        result.basis shouldBe EstimateBasis.RECONSTRUCTED
        result.anchorAt shouldBe at
        result.amount shouldBe Money.of("50", CurrencyCode.RUB)
    }

    @Test
    fun `unchecked ending total cannot confirm a reconstructed balance`() {
        val at = Instant.parse("2026-12-11T16:00:00Z")
        val anchor = historical.copy(tradingDate = at.moscowDate(), takenAt = at)
        val sale = movement("2026-12-15T10:00:00Z", OperationType.SELL)
        val (unchecked, known) = withUncheckedTotal(latest)
        val ledger = ownership(unchecked, listOf(anchor), listOf(sale)).copy(known = known)

        DividendMath.estimate(ownershipRow, ledger, afterSync) shouldBe Estimate(EstimateBasis.INCOMPLETE)
    }

    @Test
    fun `unchecked intermediate total cannot contradict a verified replay`() {
        val at = Instant.parse("2026-12-11T16:00:00Z")
        val anchor = historical.copy(tradingDate = at.moscowDate(), takenAt = at)
        val checkpointAt = Instant.parse("2026-12-15T08:00:00Z")
        val (unchecked, known) = withUncheckedTotal(latest.copy(takenAt = checkpointAt))
        val sale = movement("2026-12-15T10:00:00Z", OperationType.SELL)
        val ledger = ownership(prior = listOf(anchor, unchecked), operations = listOf(sale)).copy(known = known)

        val result = DividendMath.estimate(ownershipRow, ledger, afterSync)
        result.basis shouldBe EstimateBasis.RECONSTRUCTED
        result.amount shouldBe Money.of("50", CurrencyCode.RUB)
    }

    @Test
    fun `historical estimate requires checked totals at both endpoints`() {
        val (uncheckedHistorical, known) = withUncheckedTotal(historical)
        val (uncheckedLatest, _) = withUncheckedTotal(latest)

        DividendMath.estimate(ownershipRow, ownership(prior = listOf(uncheckedHistorical)).copy(known = known), afterSync) shouldBe
            Estimate(EstimateBasis.INCOMPLETE)
        DividendMath.estimate(ownershipRow, ownership(latest = uncheckedLatest).copy(known = known), afterSync) shouldBe
            Estimate(EstimateBasis.INCOMPLETE)
    }

    @Test
    fun `same day servicing charges do not block an observed holding`() {
        val fee = movement("2026-12-14T10:00:00Z", OperationType.OTHER).copy(
            rawType = "OPERATION_TYPE_MARGIN_FEE", instrumentUid = null, quantity = null)
        DividendMath.estimate(ownershipRow, ownership(operations = listOf(fee)), afterSync).basis shouldBe EstimateBasis.HISTORICAL
    }

    @Test
    fun `only full retained ledger permits an unanchored hypothesis and never a later repurchase`() {
        val buy = movement("2026-12-10T10:00:00Z", OperationType.BUY)
        val sale = movement("2026-12-15T10:00:00Z", OperationType.SELL)
        val bounded = ownership(prior = emptyList(), operations = listOf(buy, sale))
        DividendMath.estimate(ownershipRow, bounded, afterSync).amount shouldBe null
        val full = bounded.copy(fullLedger = true)
        val result = DividendMath.estimate(ownershipRow, full, afterSync)
        result.basis.name shouldBe "LEDGER_ONLY"
        result.amount shouldBe Money.of("50", CurrencyCode.RUB)
        result.anchorAt shouldBe null
        result.reconciledAt shouldBe latest.takenAt
        val invalid = listOf(
            listOf(sale), listOf(buy), listOf(buy, sale, sale.copy(ts = sale.ts.plusSeconds(1))),
            listOf(buy, sale, buy.copy(instrumentUid = null)), listOf(buy.copy(quantity = BigDecimal("0.5")), sale),
            listOf(buy.copy(instrumentKind = "INSTRUMENT_TYPE_ETF"), sale),
            listOf(buy.copy(positionUid = "a"), sale.copy(positionUid = "b")),
            listOf(buy, sale.copy(ts = buy.ts)), listOf(buy.copy(type = OperationType.OTHER), sale),
            listOf(buy.copy(state = OperationState.CANCELED), sale), listOf(buy.copy(accountId = 2), sale),
        )
        for (ops in invalid) DividendMath.estimate(ownershipRow, full.copy(operations = ops), afterSync).amount shouldBe null
    }

    @Test
    fun `quantity at cutoff uses verified active UID and units then checks every subsequent balance`() {
        val former = InstrumentUid("former")
        val anchor = latest.copy(tradingDate = LocalDate.parse("2026-12-08"), takenAt = Instant.parse("2026-12-08T16:00:00Z"))
        val buy = movement("2026-12-09T10:00:00Z", OperationType.BUY).copy(instrumentUid = former, quantity = BigDecimal.ONE)
        val sale = movement("2026-12-22T10:00:00Z", OperationType.SELL).copy(quantity = BigDecimal.TEN)
        val through = Instant.parse("2026-12-22T16:00:00Z")
        val current = latest.copy(tradingDate = through.moscowDate(), takenAt = through)
        val replace = ru.enzolu.invest.analytics.portfolio.InstrumentAction(former, share.uid, Instant.parse("2026-12-10T10:00:00Z"), 1, 1, "issuer")
        val split = replace.copy(from = share.uid, effectiveAt = Instant.parse("2026-12-11T09:00:00Z"), newUnits = 5)
        val later = split.copy(effectiveAt = Instant.parse("2026-12-21T09:00:00Z"), newUnits = 2)
        val events = ru.enzolu.invest.analytics.portfolio.InstrumentActions(listOf(replace, split, later))
        val ledger = ownership(current, listOf(anchor), listOf(sale, buy)).copy(actions = events)
        val result = DividendMath.estimate(ownershipRow, ledger, through)
        result.pieces shouldBe BigDecimal("5")
        result.anchorAt shouldBe anchor.takenAt
        result.reconciledAt shouldBe through
        DividendMath.estimate(ownershipRow, ledger.copy(prior = listOf(anchor, latest)), through).amount shouldBe null
        DividendMath.estimate(ownershipRow, ledger.copy(actions = null), through).amount shouldBe null
        DividendMath.estimate(ownershipRow, ledger.copy(actions = ru.enzolu.invest.analytics.portfolio.InstrumentActions(emptyList())), through).amount shouldBe null
        for (at in listOf("2026-12-14T06:00:00Z", "2026-12-16T06:00:00Z", "2026-12-20T20:59:59Z")) {
            val ambiguous = ru.enzolu.invest.analytics.portfolio.InstrumentActions(listOf(later.copy(effectiveAt = Instant.parse(at))))
            DividendMath.estimate(ownershipRow, ownership().copy(actions = ambiguous), afterSync).amount shouldBe null
        }
    }

    private val ownershipRow = DividendRow(Instant.parse("2026-12-20T00:00:00Z"), Money.of("10", CurrencyCode.RUB),
        lastBuy = Instant.parse("2026-12-14T00:00:00Z"), payment = Instant.parse("2026-12-21T00:00:00Z"))
    private val afterSync = Instant.parse("2026-12-15T16:09:00Z")
    private val historical = PortfolioSnapshot(
        accountId = 1, tradingDate = LocalDate.parse("2026-12-14"), takenAt = Instant.parse("2026-12-14T16:00:00Z"),
        totalValue = Money.of("500", CurrencyCode.RUB), cash = Money.zero(CurrencyCode.RUB), operationsSynced = true,
        positions = listOf(Position(share.uid, BigDecimal("5"), Money.of("500", CurrencyCode.RUB),
            currentPrice = null, averagePrice = null, accruedInterest = null, expectedYield = null)),
    )
    private val latest = historical.copy(tradingDate = afterSync.moscowDate(), takenAt = afterSync.minusSeconds(540),
        positions = emptyList(), cash = historical.totalValue)

    private fun ownership(latest: PortfolioSnapshot = this.latest, prior: List<PortfolioSnapshot> = listOf(historical),
                          operations: List<Operation> = emptyList()) =
        Ownership(share.uid, latest, prior, mapOf(share.uid to share), operations)

    private fun withUncheckedTotal(snapshot: PortfolioSnapshot): Pair<PortfolioSnapshot, Map<InstrumentUid, Instrument>> {
        val foreign = share.copy(uid = InstrumentUid("share-usd"), currency = CurrencyCode.USD)
        val holding = historical.positions.single().copy(instrumentUid = foreign.uid, marketValue = Money.of("20", CurrencyCode.USD))
        return snapshot.copy(positions = snapshot.positions + holding, cash = Money.of("100", CurrencyCode.RUB),
            totalValue = Money.of("50", CurrencyCode.RUB)) to mapOf(share.uid to share, foreign.uid to foreign)
    }

    private fun movement(at: String, type: OperationType) = Operation(
        brokerOpId = "$at-$type", accountId = 1, parentBrokerOpId = null, ts = Instant.parse(at), type = type,
        rawType = "OPERATION_TYPE_$type", state = OperationState.EXECUTED, instrumentUid = share.uid,
        quantity = BigDecimal("5"), price = null, amount = Money.of("500", CurrencyCode.RUB),
    )
}
