package ru.enzolu.invest.broker.tinvest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.tinkoff.piapi.contract.v1.MoneyValue
import ru.tinkoff.piapi.contract.v1.PortfolioPosition
import ru.tinkoff.piapi.contract.v1.PortfolioResponse

class PortfolioMappingTest {

    private val takenAt = Instant.parse("2026-10-29T16:05:00Z")

    private fun rub(amount: String) = Money.of(amount, CurrencyCode.RUB)

    private val cashPosition = PortfolioPosition.newBuilder()
        .setInstrumentType("currency").setInstrumentUid("rub-uid").setQuantity(quotation("10000"))
        .setCurrentPrice(moneyValue("1")).build()

    private val share = PortfolioPosition.newBuilder()
        .setInstrumentType("share").setInstrumentUid("sber-uid").setQuantity(quotation("100.000000000"))
        .setCurrentPrice(moneyValue("300.5")).setAveragePositionPrice(moneyValue("280.12"))
        .setExpectedYield(quotation("2038")).build()

    private val bond = PortfolioPosition.newBuilder()
        .setInstrumentType("bond").setInstrumentUid("bond-uid").setQuantity(quotation("10"))
        .setCurrentPrice(moneyValue("980")).setAveragePositionPrice(moneyValue("990"))
        .setCurrentNkd(moneyValue("12.34")).setExpectedYield(quotation("-100")).build()

    @Test
    fun `explicit zero accrued interest on bonds is distinct from missing data`() {
        bond.toBuilder().setCurrentNkd(moneyValue("0")).build().toPosition().accruedInterest shouldBe rub("0")
        bond.toBuilder().clearCurrentNkd().build().toPosition().accruedInterest shouldBe null
        share.toBuilder().setCurrentNkd(moneyValue("0")).build().toPosition().accruedInterest shouldBe null
    }

    @Test
    fun `portfolio maps totals, cash and non-currency positions`() {
        val response = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(moneyValue("49973.4")).setTotalAmountCurrencies(moneyValue("10000"))
            .addPositions(cashPosition).addPositions(share).addPositions(bond)
            .build()

        response.toSnapshot(7, takenAt) shouldBe PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-10-29"),
            takenAt = takenAt,
            totalValue = rub("49973.4"),
            cash = rub("10000"),
            positions = listOf(
                Position(InstrumentUid("sber-uid"), BigDecimal("100"), rub("30050"), rub("300.5"), rub("280.12"), null, rub("2038")),
                Position(InstrumentUid("bond-uid"), BigDecimal("10"), rub("9800"), rub("980"), rub("990"), rub("123.4"), rub("-100")),
            ),
        )
    }

    @Test
    fun `absent aggregates retain legacy zero amounts but are not observations`() {
        val snapshot = PortfolioResponse.getDefaultInstance().toSnapshot(7, takenAt)

        snapshot.totalValue shouldBe rub("0")
        snapshot.cash shouldBe rub("0")
        snapshot.observedTotalValue shouldBe null
        snapshot.observedCash shouldBe null
        snapshot.positions shouldBe emptyList()
    }

    @Test
    fun `an explicit zero total is observed independently of an invalid cash field`() {
        val snapshot = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(moneyValue("0"))
            .setTotalAmountCurrencies(moneyValue("20", "?"))
            .build().toSnapshot(7, takenAt)

        snapshot.observedTotalValue shouldBe rub("0")
        snapshot.cash shouldBe rub("0")
        snapshot.observedCash shouldBe null
    }

    @Test
    fun `an explicit zero cash amount is observed independently of a malformed total`() {
        val snapshot = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(MoneyValue.newBuilder().setCurrency("rub").setNano(1_000_000_000))
            .setTotalAmountCurrencies(moneyValue("0"))
            .build().toSnapshot(7, takenAt)

        snapshot.totalValue shouldBe rub("0")
        snapshot.observedTotalValue shouldBe null
        snapshot.observedCash shouldBe rub("0")
    }

    @Test
    fun `a position without a current price has zero market value`() {
        val position = share.toBuilder().clearCurrentPrice().build().toPosition()

        position.marketValue shouldBe rub("0")
        position.currentPrice shouldBe null
    }
}
