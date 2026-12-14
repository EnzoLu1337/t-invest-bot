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

    private fun movement(at: String, type: OperationType) = Operation(
        brokerOpId = "$at-$type", accountId = 1, parentBrokerOpId = null, ts = Instant.parse(at), type = type,
        rawType = "OPERATION_TYPE_$type", state = OperationState.EXECUTED, instrumentUid = share.uid,
        quantity = BigDecimal("5"), price = null, amount = Money.of("500", CurrencyCode.RUB),
    )
}
