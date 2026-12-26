package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Optional
import ru.enzolu.invest.config.TinvestProperties
import ru.enzolu.invest.config.WebShadowPnl
import ru.enzolu.invest.config.shadowStatusSource
import ru.enzolu.invest.config.toWebSandboxPortfolio
import ru.enzolu.invest.config.toWebShadowOrder
import ru.enzolu.invest.config.webPortfolioState
import ru.enzolu.invest.domain.instrument.Instrument
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.AccountRepository
import ru.enzolu.invest.domain.port.InstrumentRepository
import ru.enzolu.invest.domain.port.SandboxOrderReceipt
import ru.enzolu.invest.domain.port.SandboxPortfolioReader
import ru.enzolu.invest.domain.port.ShadowOrderRepository
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import ru.enzolu.invest.domain.portfolio.Position
import ru.enzolu.invest.domain.policy.TradeSide
import ru.enzolu.invest.domain.port.ShadowOrder
import ru.enzolu.invest.domain.port.ShadowOrderStatus
import org.junit.jupiter.api.Test

class WebShadowPortfolioMappingTest {
    @Test
    fun `sandbox portfolio uses stored ticker and instrument name`() {
        val uid = InstrumentUid("sandbox-uid")
        val snapshot = PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-12-20"),
            takenAt = Instant.parse("2026-12-20T12:00:00Z"),
            totalValue = Money.of("1000", CurrencyCode.RUB),
            cash = Money.of("500", CurrencyCode.RUB),
            positions = listOf(Position(uid, BigDecimal("2"), Money.of("500", CurrencyCode.RUB), null, null, null, null)),
        )
        val instrument = Instrument(
            uid = uid, figi = "figi", ticker = "SBER", classCode = "TQBR", isin = null,
            type = InstrumentType.SHARE, name = "Сбербанк", sector = null, lot = 1,
            currency = CurrencyCode.RUB, nominal = null, flags = emptySet(), emitterId = null,
            updatedAt = Instant.parse("2026-12-20T11:00:00Z"),
        )

        val position = snapshot.toWebSandboxPortfolio(mapOf(uid to instrument)).positions.single()

        position.ticker shouldBe "SBER"
        position.name shouldBe "Сбербанк"
    }

    @Test
    fun `sandbox order history links recommendation and omits broker identifiers`() {
        val uid = InstrumentUid("sandbox-uid")
        val order = ShadowOrder(
            idempotencyKey = "shadow:secret-key",
            recommendationRunId = 42,
            issuedDate = LocalDate.parse("2026-12-20"),
            accountId = 7,
            instrumentUid = uid,
            side = TradeSide.BUY,
            requestedLots = 2,
            quantityUnits = BigDecimal("2"),
            limitPrice = BigDecimal("100"),
            referencePrice = BigDecimal("99"),
            createdAt = Instant.parse("2026-12-20T12:00:00Z"),
            status = ShadowOrderStatus.FILLED,
            brokerOrderId = "broker-secret",
            executedLots = 2,
            executedPrice = BigDecimal("100"),
            receivedAt = Instant.parse("2026-12-20T12:01:00Z"),
        )

        val web = order.toWebShadowOrder(emptyMap())

        web.recommendationRunId shouldBe 42
        web.instrument shouldBe "Инструмент без названия"
        web.status shouldBe "FILLED"
        web.fillRatio shouldBe "1.000000000000"
    }

    @Test
    fun `sandbox portfolio state distinguishes fresh stale and unavailable data`() {
        val fresh = PortfolioSnapshot(
            accountId = 7,
            tradingDate = LocalDate.parse("2026-12-21"),
            takenAt = Instant.parse("2026-12-21T11:00:00Z"),
            totalValue = Money.of("1", CurrencyCode.RUB),
            cash = Money.of("1", CurrencyCode.RUB),
            positions = emptyList(),
        )
        val now = Instant.parse("2026-12-21T12:00:00Z")

        webPortfolioState(true, 1, Result.success(fresh), fresh, now) shouldBe "FRESH"
        webPortfolioState(true, 1, Result.success(fresh.copy(takenAt = now.minusSeconds(86_401))),
            fresh.copy(takenAt = now.minusSeconds(86_401)), now) shouldBe "STALE"
        webPortfolioState(true, 1, Result.failure(IllegalStateException()), null, now) shouldBe "UNAVAILABLE"
        webPortfolioState(true, 0, null, null, now) shouldBe "NO_ACCOUNT"
    }

    @Test
    fun `realized pnl follows the single active shadow account even without a portfolio snapshot`() {
        val status = status(listOf(active, active.copy(id = 9, kind = AccountKind.REAL)))

        status.pnl.realized?.amount?.toBigDecimal() shouldBe BigDecimal("2.000000000")
        status.pnl.realizedComplete shouldBe true
        status.pnl.unrealized shouldBe null
        status.execution.orders shouldBe 4
    }

    @Test
    fun `ambiguous or missing shadow account leaves both pnl values unknown`() {
        for (accounts in listOf(emptyList(), listOf(active, active.copy(id = 8)), listOf(active.copy(id = null)))) {
            status(accounts).pnl shouldBe WebShadowPnl()
        }
    }

    @Test
    fun `foreign snapshot cannot supply unrealized pnl`() {
        val foreign = PortfolioSnapshot(
            accountId = 8, tradingDate = today, takenAt = now, totalValue = Money.zero(CurrencyCode.RUB),
            cash = Money.zero(CurrencyCode.RUB), positions = emptyList(),
        )
        val status = status(listOf(active), SandboxPortfolioReader { foreign })

        status.pnl.unrealized shouldBe null
        status.pnl.unrealizedComplete shouldBe false
        status.portfolio shouldBe null
    }

    private val active = Account(7, "sandbox", AccountKind.SANDBOX_SHADOW, "sandbox", active = true)
    private val now = Instant.parse("2026-12-21T12:00:00Z")
    private val today = LocalDate.parse("2026-12-21")

    private fun status(activeAccounts: List<Account>, reader: SandboxPortfolioReader? = null) = shadowStatusSource(
        accounts = object : AccountRepository {
            override fun findAllActive() = activeAccounts
            override fun upsert(account: Account): Account = error("read only")
            override fun findByBrokerAccountId(brokerAccountId: String): Account? = error("unused")
        },
        orders = object : ShadowOrderRepository {
            override fun find(from: LocalDate, through: LocalDate) = listOf(
                fill(8, TradeSide.BUY, "1", 4), fill(8, TradeSide.SELL, "5", 3),
                fill(7, TradeSide.BUY, "10", 2), fill(7, TradeSide.SELL, "12", 1),
            )
            override fun insertPlanned(order: ShadowOrder): Boolean = error("read only")
            override fun recordReceipt(idempotencyKey: String, receipt: SandboxOrderReceipt,
                status: ShadowOrderStatus): Boolean = error("read only")
        },
        properties = TinvestProperties(sandboxEnabled = true),
        shadow = Optional.empty(),
        sandboxPortfolio = Optional.ofNullable(reader),
        instruments = object : InstrumentRepository {
            override fun findByUids(uids: Collection<InstrumentUid>) = emptyList<Instrument>()
            override fun findByUid(uid: InstrumentUid): Instrument? = error("unused")
            override fun upsert(instrument: Instrument): Unit = error("read only")
        },
        clock = Clock.fixed(now, ZoneOffset.UTC),
    ).read()

    private fun fill(accountId: Long, side: TradeSide, price: String, secondsAgo: Long) = ShadowOrder(
        idempotencyKey = "fill-$secondsAgo", recommendationRunId = 1, issuedDate = today,
        accountId = accountId, instrumentUid = InstrumentUid("share"), side = side,
        requestedLots = 1, quantityUnits = BigDecimal.ONE, limitPrice = BigDecimal(price),
        referencePrice = BigDecimal(price), createdAt = now.minusSeconds(secondsAgo),
        status = ShadowOrderStatus.FILLED, brokerOrderId = "fill-$secondsAgo", executedLots = 1,
        executedPrice = BigDecimal(price), executedCurrency = "RUB", receivedAt = now.minusSeconds(secondsAgo),
    )
}
