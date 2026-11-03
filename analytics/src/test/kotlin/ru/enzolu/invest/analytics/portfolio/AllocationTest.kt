package ru.enzolu.invest.analytics.portfolio

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.FxRate
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class AllocationTest {

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)
    private fun usd(amount: String) = Money.of(amount, CurrencyCode.USD)

    private val sber = InstrumentUid("sber")
    private val sberp = InstrumentUid("sberp")
    private val ofz = InstrumentUid("ofz")
    private val fund = InstrumentUid("fund")

    private fun instrument(uid: InstrumentUid, ticker: String, type: InstrumentType, sector: String?, currency: CurrencyCode) =
        Instrument(
            uid = uid, figi = "FIGI-$ticker", ticker = ticker, classCode = "TQBR", isin = null, type = type, name = ticker,
            sector = sector, lot = 1, currency = currency,
            nominal = if (type == InstrumentType.BOND) rub("1000") else null,
            flags = emptySet(), emitterId = null, updatedAt = Instant.parse("2026-10-30T10:00:00Z"),
        )

    private val instruments = mapOf(
        sber to instrument(sber, "SBER", InstrumentType.SHARE, "financial", CurrencyCode.RUB),
        sberp to instrument(sberp, "SBERP", InstrumentType.SHARE, "financial", CurrencyCode.RUB),
        ofz to instrument(ofz, "SU26233RMFS5", InstrumentType.BOND, "government", CurrencyCode.RUB),
        fund to instrument(fund, "FXUS", InstrumentType.ETF, null, CurrencyCode.USD),
    )

    private val issuers = mapOf(sber to "484", sberp to "484", ofz to "1228")

    private fun position(uid: InstrumentUid, value: Money, accrued: Money? = null) =
        Position(uid, BigDecimal.ONE, value, null, null, accrued, null)

    private val snapshot = PortfolioSnapshot(
        accountId = 1, tradingDate = LocalDate.parse("2026-10-30"), takenAt = Instant.parse("2026-10-30T16:00:00Z"),
        totalValue = rub("3500"), cash = rub("285"),
        positions = listOf(
            position(sber, rub("1000")),
            position(sberp, rub("500")),
            position(ofz, rub("900"), accrued = rub("15")),
            position(fund, usd("10")),
        ),
    )

    private val usdRate = FxRate(CurrencyCode.USD, CurrencyCode.RUB, BigDecimal("80"), Instant.parse("2026-10-29T21:00:00Z"))

    private fun slice(key: String, label: String, value: String, total: String = "3500") =
        Slice(key, label, rub(value), Ratio.of(rub(value), rub(total)))

    @Test
    fun `groups positions and cash by class, sector, currency and issuer`() {
        val allocation = AllocationCalculator.of(snapshot, instruments, issuers, mapOf(CurrencyCode.USD to usdRate))!!

        allocation.total shouldBe rub("3500")
        allocation.unconverted shouldBe emptyList()
        allocation.byClass shouldContainExactly listOf(
            slice("SHARE", "SHARE", "1500"),
            slice("BOND", "BOND", "915"),
            slice("ETF", "ETF", "800"),
            slice("CASH", "CASH", "285"),
        )
        allocation.bySector shouldContainExactly listOf(
            slice("financial", "financial", "1500"),
            slice("government", "government", "915"),
            slice("UNKNOWN", "UNKNOWN", "800"),
            slice("CASH", "CASH", "285"),
        )
        allocation.byCurrency shouldContainExactly listOf(
            slice("RUB", "RUB", "2700"),
            slice("USD", "USD", "800"),
        )
        allocation.byIssuer shouldContainExactly listOf(
            slice("484", "SBER, SBERP", "1500"),
            slice("1228", "SU26233RMFS5", "915"),
            slice("FXUS", "FXUS", "800"),
            slice("CASH", "CASH", "285"),
        )
    }

    @Test
    fun `a position without an FX rate is left out and listed`() {
        val allocation = AllocationCalculator.of(snapshot, instruments, issuers, emptyMap())!!

        allocation.total shouldBe rub("2700")
        allocation.unconverted shouldBe listOf(fund)
        allocation.byClass.map { it.key } shouldContainExactly listOf("SHARE", "BOND", "CASH")
    }

    @Test
    fun `an unknown instrument keeps its uid as issuer and an empty portfolio has no allocation`() {
        val unknown = InstrumentUid("unknown-uid")
        val allocation = AllocationCalculator.of(
            snapshot.copy(positions = listOf(position(unknown, rub("100"))), cash = rub("0")), emptyMap(), emptyMap(), emptyMap(),
        )!!

        allocation.byClass shouldContainExactly listOf(Slice("UNKNOWN", "UNKNOWN", rub("100"), Ratio.ofPercent("100")))
        allocation.byIssuer shouldContainExactly listOf(Slice("unknown-uid", "unknown-uid", rub("100"), Ratio.ofPercent("100")))
        AllocationCalculator.of(snapshot.copy(positions = emptyList(), cash = rub("0")), emptyMap(), emptyMap(), emptyMap()) shouldBe null
    }

    @Test
    fun `slices are sorted by value whatever the position order`() {
        val reversed = snapshot.copy(
            cash = rub("2000"),
            positions = listOf(
                position(fund, usd("10")),
                position(ofz, rub("900"), accrued = rub("15")),
                position(sberp, rub("500")),
                position(sber, rub("1000")),
            ),
        )
        val allocation = AllocationCalculator.of(reversed, instruments, issuers, mapOf(CurrencyCode.USD to usdRate))!!

        allocation.total shouldBe rub("5215")
        allocation.byClass shouldContainExactly listOf(
            slice("CASH", "CASH", "2000", "5215"),
            slice("SHARE", "SHARE", "1500", "5215"),
            slice("BOND", "BOND", "915", "5215"),
            slice("ETF", "ETF", "800", "5215"),
        )
        allocation.byCurrency shouldContainExactly listOf(
            slice("RUB", "RUB", "4415", "5215"),
            slice("USD", "USD", "800", "5215"),
        )
        allocation.byIssuer shouldContainExactly listOf(
            slice("CASH", "CASH", "2000", "5215"),
            slice("484", "SBER, SBERP", "1500", "5215"),
            slice("1228", "SU26233RMFS5", "915", "5215"),
            slice("FXUS", "FXUS", "800", "5215"),
        )
    }

    @Test
    fun `a rate into another currency leaves the position out`() {
        val usdCny = FxRate(CurrencyCode.USD, CurrencyCode.CNY, BigDecimal("7"), Instant.parse("2026-10-29T21:00:00Z"))
        val allocation = AllocationCalculator.of(snapshot, instruments, issuers, mapOf(CurrencyCode.USD to usdCny))!!

        allocation.total shouldBe rub("2700")
        allocation.unconverted shouldBe listOf(fund)
    }

    @Test
    fun `accrued interest in another currency than the market value is converted separately`() {
        val mixed = snapshot.copy(positions = listOf(position(ofz, rub("900"), accrued = usd("15"))))

        val converted = AllocationCalculator.of(mixed, instruments, issuers, mapOf(CurrencyCode.USD to usdRate))!!
        converted.total shouldBe rub("2385")
        converted.unconverted shouldBe emptyList()
        converted.byClass shouldContainExactly listOf(
            slice("BOND", "BOND", "2100", "2385"),
            slice("CASH", "CASH", "285", "2385"),
        )

        val withoutRate = AllocationCalculator.of(mixed, instruments, issuers, emptyMap())!!
        withoutRate.total shouldBe rub("285")
        withoutRate.unconverted shouldBe listOf(ofz)
        withoutRate.byClass.map { it.key } shouldContainExactly listOf("CASH")
    }
}
