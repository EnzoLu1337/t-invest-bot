package ru.enzolu.invest.digest.facts

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.digest.ContextAvailability
import ru.enzolu.invest.domain.digest.ContextMoney
import ru.enzolu.invest.domain.digest.DigestInstrument
import ru.enzolu.invest.domain.digest.FactSheet
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.BrokerAccountType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position

class RecommendationContextTest {
    @Test
    fun `sandbox projection maps local UIDs to bounded instrument refs and preserves incomplete state`() {
        val now = Instant.parse("2026-12-21T18:00:00Z")
        val uid = InstrumentUid("sandbox-uid")
        val input = DigestInput(
            sheet = FactSheet(
                date = LocalDate.parse("2026-12-21"), capturedAt = now,
                accounts = emptyList(), instruments = listOf(DigestInstrument("I1", "SBER", "Sber")),
                facts = emptyList(), issues = emptySet(), marketGaps = emptyList(),
                policyStatus = null, commentaryAllowed = true,
            ),
            policy = null,
            analyses = emptyMap(),
            instrumentUids = mapOf("I1" to uid),
        )
        val portfolio = PortfolioSnapshot(
            accountId = 7, tradingDate = LocalDate.parse("2026-12-21"), takenAt = now.minusSeconds(3600),
            totalValue = Money.of("1000", CurrencyCode.RUB), cash = Money.of("400", CurrencyCode.RUB),
            positions = listOf(Position(uid, BigDecimal("2"), Money.of("600", CurrencyCode.RUB),
                Money.of("300", CurrencyCode.RUB), Money.of("290", CurrencyCode.RUB), null, null)),
            totalValueObserved = true, cashObserved = false,
        )
        val order = ShadowOrder(
            idempotencyKey = "idempotency", recommendationRunId = 3,
            issuedDate = LocalDate.parse("2026-12-20"), accountId = 7, instrumentUid = uid,
            side = TradeSide.BUY, requestedLots = 2, quantityUnits = BigDecimal("2"),
            limitPrice = BigDecimal("300"), referencePrice = BigDecimal("295"), createdAt = now.minusSeconds(7200),
            status = ShadowOrderStatus.PARTIAL, brokerOrderId = "broker-order", executedLots = 1,
            executedPrice = BigDecimal("301"), receivedAt = now.minusSeconds(1800), executedCurrency = "rub",
        )
        val result = input.withSandboxContext(ContextAvailability.INCOMPLETE, portfolio, listOf(order), now)
        result.sandboxContext.state shouldBe ContextAvailability.INCOMPLETE
        result.sandboxContext.positions.single().instrumentRef shouldBe "I1"
        result.sandboxContext.positions.single().costBasisComplete shouldBe true
        result.sandboxContext.executions.single().instrumentRef shouldBe "I1"
        result.sandboxContext.executions.single().recommendationRunId shouldBe 3L
        result.sandboxContext.executions.single().fillRatio shouldBe BigDecimal("0.500000000000")
        result.sandboxContext.executions.single().adverseSlippage shouldBe BigDecimal("0.020338983051")
        val ambiguous = input.withSandboxContext(ContextAvailability.INCOMPLETE, portfolio,
            listOf(order.copy(bond = true), order.copy(executedCurrency = null)), now)
        ambiguous.sandboxContext.executions.all { it.adverseSlippage == null } shouldBe true
        result.sandboxContext.cash shouldBe ContextMoney(BigDecimal("400.000000000"), CurrencyCode.RUB)
    }
}
