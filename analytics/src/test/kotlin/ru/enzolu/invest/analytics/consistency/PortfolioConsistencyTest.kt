package ru.enzolu.invest.analytics.consistency

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.money.Ratio
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class PortfolioConsistencyTest {

    private val sber = InstrumentUid("sber-uid")
    private val bond = InstrumentUid("bond-uid")

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private fun instrument(uid: InstrumentUid) = Instrument(
        uid = uid, figi = "FIGI-$uid", ticker = "T-$uid", classCode = "TQBR", isin = null, type = InstrumentType.SHARE,
        name = "Name $uid", sector = null, lot = 1, currency = CurrencyCode.RUB, nominal = null, flags = emptySet(),
        emitterId = null, updatedAt = Instant.parse("2026-10-29T10:00:00Z"),
    )

    private fun position(uid: InstrumentUid, value: Money, accrued: Money? = null) =
        Position(uid, BigDecimal("10"), value, null, null, accrued, null)

    private fun snapshot(total: String, cash: String, vararg positions: Position) = PortfolioSnapshot(
        accountId = 1, tradingDate = LocalDate.parse("2026-10-29"), takenAt = Instant.parse("2026-10-29T16:05:00Z"),
        totalValue = rub(total), cash = rub(cash), positions = positions.toList(),
    )

    private val known = mapOf(sber to instrument(sber), bond to instrument(bond))

    @Test
    fun `positions with accrued interest plus cash matching the total are consistent`() {
        val report = PortfolioConsistency.check(
            snapshot("100000", "10000", position(sber, rub("60000")), position(bond, rub("29900"), rub("100"))),
            known,
        )

        report shouldBe ConsistencyReport(emptyList(), totalChecked = true)
        report.ok shouldBe true
    }

    @Test
    fun `a deviation within half a percent is accepted`() {
        PortfolioConsistency.check(snapshot("100000", "10000", position(sber, rub("89600"))), known).ok shouldBe true
    }

    @Test
    fun `a deviation above half a percent is a total mismatch`() {
        val report = PortfolioConsistency.check(snapshot("100000", "10000", position(sber, rub("89000"))), known)

        report.problems shouldBe listOf(TotalMismatch(rub("99000"), rub("100000"), Ratio.ofPercent("1")))
    }

    @Test
    fun `a position without a known instrument is reported`() {
        val unknown = InstrumentUid("futures-uid")

        val report = PortfolioConsistency.check(
            snapshot("100000", "10000", position(sber, rub("80000")), position(unknown, rub("10000"))),
            known,
        )

        report.problems shouldBe listOf(UnresolvedInstrument(unknown))
    }

    @Test
    fun `foreign cash alone makes the direct sum unavailable`() {
        val mixed = snapshot("100000", "10000", position(sber, rub("90000")))
            .copy(cash = Money.of("100", CurrencyCode.USD))

        PortfolioConsistency.check(mixed, known) shouldBe ConsistencyReport(emptyList(), totalChecked = false)
    }

    @Test
    fun `the total check is skipped when a position is in a foreign currency`() {
        val usd = position(sber, Money.of("100", CurrencyCode.USD))

        PortfolioConsistency.check(snapshot("100000", "10000", usd), known) shouldBe
            ConsistencyReport(emptyList(), totalChecked = false)
    }

    @Test
    fun `an empty account with zero total is consistent`() {
        PortfolioConsistency.check(snapshot("0", "0"), known).ok shouldBe true
    }
}
