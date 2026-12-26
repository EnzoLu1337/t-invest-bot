package ru.enzolu.invest.broker.tinvest

import java.math.BigDecimal
import io.grpc.Status
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import ru.enzolu.invest.domain.instrument.BondFlag
import ru.enzolu.invest.domain.instrument.InstrumentType
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.instrument.ShareType
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.port.BrokerAccount
import ru.enzolu.invest.domain.port.BrokerException
import ru.enzolu.invest.domain.portfolio.Account
import ru.enzolu.invest.domain.portfolio.AccountKind
import ru.tinkoff.piapi.contract.v1.AccessLevel
import ru.tinkoff.piapi.contract.v1.Account as ProtoAccount
import ru.tinkoff.piapi.contract.v1.AccountStatus
import ru.tinkoff.piapi.contract.v1.Bond
import ru.tinkoff.piapi.contract.v1.GetOperationsByCursorResponse
import ru.tinkoff.piapi.contract.v1.Instrument as ProtoInstrument
import ru.tinkoff.piapi.contract.v1.InstrumentType as ProtoInstrumentType
import ru.tinkoff.piapi.contract.v1.OperationItem
import ru.tinkoff.piapi.contract.v1.OperationState
import ru.tinkoff.piapi.contract.v1.OperationType
import ru.tinkoff.piapi.contract.v1.PortfolioRequest
import ru.tinkoff.piapi.contract.v1.PortfolioResponse
import ru.tinkoff.piapi.contract.v1.Share
import ru.tinkoff.piapi.contract.v1.ShareType as ProtoShareType

class TinvestBrokerTest {
    private val now = Instant.parse("2026-10-29T16:05:00Z")
    private val users = FakeUsers()
    private val operations = FakeOperations()
    private val instruments = FakeInstruments()
    private val marketData = FakeMarketData()
    private val server = InProcessTinvest(users, operations, instruments, marketData)
    private val broker = TinvestBroker(server.channel, Clock.fixed(now, ZoneOffset.UTC), GrpcRetry(sleeper = {}))
    private val account = Account(7, "2000123456", AccountKind.REAL, "Брокерский счёт", true)
    @AfterEach fun close() = server.close()

    @Test fun `accounts requests open accounts and skips those without access`() {
        users.accounts = listOf(
            ProtoAccount.newBuilder().setId("2000123456").setName("Брокерский счёт")
                .setOpenedDate(timestamp("2024-01-10T00:00:00Z"))
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("2000999999").setName("Чужой")
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_NO_ACCESS).build(),
        )
        broker.accounts() shouldBe listOf(
            BrokerAccount("2000123456", "Брокерский счёт", Instant.parse("2024-01-10T00:00:00Z")),
        )
        users.requests.single().status shouldBe AccountStatus.ACCOUNT_STATUS_OPEN
    }
    @Test fun `portfolio is requested in rubles for the broker account id`() {
        operations.portfolio = PortfolioResponse.newBuilder()
            .setTotalAmountPortfolio(moneyValue("1000"))
            .setTotalAmountCurrencies(moneyValue("1000"))
            .build()
        val snapshot = broker.portfolio(account)
        snapshot.accountId shouldBe 7
        snapshot.takenAt shouldBe now
        snapshot.totalValue shouldBe Money.of("1000", CurrencyCode.RUB)
        operations.portfolioRequests.single().accountId shouldBe "2000123456"
        operations.portfolioRequests.single().currency shouldBe PortfolioRequest.CurrencyRequest.RUB
    }
    @Test fun `transient failures are retried`() {
        operations.portfolioFailures += listOf(Status.UNAVAILABLE, Status.UNAVAILABLE)
        broker.portfolio(account)
        operations.portfolioRequests.size shouldBe 3
    }
    @Test fun `bare unavailable status has no dangling colon after retries`() {
        operations.portfolioFailures += listOf(
            Status.UNAVAILABLE,
            Status.UNAVAILABLE,
            Status.UNAVAILABLE,
            Status.UNAVAILABLE,
        )
        val error = shouldThrow<BrokerException> { broker.portfolio(account) }
        error.message shouldBe "T-Invest GetPortfolio UNAVAILABLE"
    }
    @Test fun `permanent failures become BrokerException`() {
        operations.portfolioFailures += Status.UNAUTHENTICATED.withDescription("40003")
        val error = shouldThrow<BrokerException> {
            broker.portfolio(account)
        }
        error.message shouldBe "T-Invest GetPortfolio UNAUTHENTICATED: 40003"
        operations.portfolioRequests.size shouldBe 1
    }
    @Test fun `operations are paged with the cursor and returned oldest first`() {
        fun item(id: String, ts: String) = OperationItem.newBuilder()
            .setId(id)
            .setDate(timestamp(ts))
            .setType(OperationType.OPERATION_TYPE_COUPON)
            .setState(OperationState.OPERATION_STATE_EXECUTED)
            .setPayment(moneyValue("10"))
            .build()
        operations.pages = mapOf(
            "" to GetOperationsByCursorResponse.newBuilder().setHasNext(true).setNextCursor("c2")
                .addItems(item("op-new", "2026-10-28T10:00:00Z")).build(),
            "c2" to GetOperationsByCursorResponse.newBuilder().setHasNext(false)
                .addItems(item("op-old", "2026-10-01T10:00:00Z")).build(),
        )
        operations.pages = operations.pages + (
            "c2" to GetOperationsByCursorResponse.newBuilder()
                .setHasNext(false)
                .addItems(item("op-at-to", "2026-10-29T16:05:00Z"))
                .addItems(item("op-old", "2026-10-01T10:00:00Z"))
                .build()
        )
        val from = Instant.parse("2024-01-10T00:00:00Z")
        broker.operations(account, from, now).map { it.brokerOpId } shouldBe listOf("op-old", "op-new")
        val (first, second) = operations.operationRequests
        first.accountId shouldBe "2000123456"
        first.hasCursor() shouldBe false
        first.from shouldBe timestamp("2024-01-10T00:00:00Z")
        first.to shouldBe timestamp("2026-10-29T16:05:00Z")
        first.limit shouldBe 1000
        first.withoutTrades shouldBe true
        second.cursor shouldBe "c2"
    }
    @Test fun `a share instrument gets its sector from ShareBy`() {
        instruments.instruments = mapOf(
            "sber-uid" to baseInstrument("sber-uid", ProtoInstrumentType.INSTRUMENT_TYPE_SHARE),
        )
        instruments.shares = mapOf("sber-uid" to Share.newBuilder().setSector("financial").build())
        val instrument = broker.instrument(InstrumentUid("sber-uid"))!!
        instrument.type shouldBe InstrumentType.SHARE
        instrument.sector shouldBe "financial"
        instrument.updatedAt shouldBe now
    }
    @Test fun `ShareBy preserves explicit subtypes without inferring absent or unrecognized values`() {
        val expected = mapOf(
            "common" to (ProtoShareType.SHARE_TYPE_COMMON.number to ShareType.COMMON),
            "preferred" to (ProtoShareType.SHARE_TYPE_PREFERRED.number to ShareType.PREFERRED),
            "adr" to (ProtoShareType.SHARE_TYPE_ADR.number to ShareType.ADR),
            "gdr" to (ProtoShareType.SHARE_TYPE_GDR.number to ShareType.GDR),
            "mlp" to (ProtoShareType.SHARE_TYPE_MLP.number to ShareType.MLP),
            "ny-registered" to (ProtoShareType.SHARE_TYPE_NY_REG_SHRS.number to ShareType.NY_REG_SHRS),
            "closed-end" to (ProtoShareType.SHARE_TYPE_CLOSED_END_FUND.number to ShareType.CLOSED_END_FUND),
            "reit" to (ProtoShareType.SHARE_TYPE_REIT.number to ShareType.REIT),
            "unspecified" to (ProtoShareType.SHARE_TYPE_UNSPECIFIED.number to null),
            "future" to (9876 to null),
            "absent" to (null to null),
        )
        instruments.instruments = expected.keys.associateWith { baseInstrument(it, ProtoInstrumentType.INSTRUMENT_TYPE_SHARE) }
        instruments.shares = expected.mapValues { (_, subtype) ->
            Share.newBuilder().apply { subtype.first?.let(::setShareTypeValue) }.build()
        }

        expected.keys.associateWith { requireNotNull(broker.instrument(InstrumentUid(it))).shareType } shouldBe
            expected.mapValues { (_, subtype) -> subtype.second }
    }

    @Test fun `a bond instrument gets nominal and flags from BondBy`() {
        instruments.instruments = mapOf(
            "bond-uid" to baseInstrument("bond-uid", ProtoInstrumentType.INSTRUMENT_TYPE_BOND),
        )
        instruments.bonds = mapOf(
            "bond-uid" to Bond.newBuilder()
                .setUid("bond-uid")
                .setTicker(instruments.instruments.getValue("bond-uid").ticker)
                .setClassCode(instruments.instruments.getValue("bond-uid").classCode)
                .setLot(instruments.instruments.getValue("bond-uid").lot)
                .setMinPriceIncrement(ru.tinkoff.piapi.contract.v1.Quotation.newBuilder().setNano(10_000_000))
                .setSector("government")
                .setAmortizationFlag(true)
                .setNominal(moneyValue("1000"))
                .build(),
        )
        val instrument = broker.instrument(InstrumentUid("bond-uid"))!!
        instrument.nominal shouldBe Money.of("1000", CurrencyCode.RUB)
        instrument.flags shouldBe setOf(BondFlag.AMORTIZING)
        instrument.bondTickPoints?.compareTo("0.01".toBigDecimal()) shouldBe 0
        val original = instruments.bonds.getValue("bond-uid")
        for (invalid in listOf(original.toBuilder().setClassCode("OTHER").build(),
            original.toBuilder().clearNominal().setInitialNominal(original.nominal).build())) {
            instruments.bonds = mapOf("bond-uid" to invalid)
            broker.instrument(InstrumentUid("bond-uid"))!!.bondTickPoints shouldBe null
        }
    }
    @Test fun `unknown uids and unmodelled kinds give null`() {
        instruments.instruments = mapOf(
            "fut-uid" to baseInstrument("fut-uid", ProtoInstrumentType.INSTRUMENT_TYPE_FUTURES),
        )
        broker.instrument(InstrumentUid("missing-uid")) shouldBe null
        broker.instrument(InstrumentUid("fut-uid")) shouldBe null
    }
    @Test fun `an unpersisted account is rejected`() {
        val error = shouldThrow<IllegalArgumentException> { broker.portfolio(account.copy(id = null)) }
        error.message!! shouldContain "2000123456"
    }
    private fun baseInstrument(uid: String, kind: ProtoInstrumentType) = ProtoInstrument.newBuilder()
        .setUid(uid)
        .setFigi("FIGI-$uid")
        .setTicker("T-$uid")
        .setClassCode("TQBR")
        .setName("Name $uid")
        .setLot(1)
        .setCurrency("rub")
        .setInstrumentKind(kind)
        .build()

    @Test
    fun `account types map from T-API`() {
        users.accounts = listOf(
            ProtoAccount.newBuilder().setId("broker").setName("Брокер").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_TINKOFF)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("iis").setName("ИИС").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_TINKOFF_IIS)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("box").setName("Копилка").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_INVEST_BOX)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
            ProtoAccount.newBuilder().setId("dfa").setName("ЦФА").setType(ru.tinkoff.piapi.contract.v1.AccountType.ACCOUNT_TYPE_DFA)
                .setAccessLevel(AccessLevel.ACCOUNT_ACCESS_LEVEL_READ_ONLY).build(),
        )
        broker.accounts().map { it.type } shouldBe listOf(
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.BROKERAGE,
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.IIS,
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.INVEST_BOX,
            ru.enzolu.invest.domain.portfolio.BrokerAccountType.DFA,
        )
    }

    @Test
    fun `qualified and ETF focus metadata map from T-API`() {
        instruments.instruments = mapOf(
            "qualified-share" to baseInstrument("qualified-share", ProtoInstrumentType.INSTRUMENT_TYPE_SHARE),
            "qualified-etf" to baseInstrument("qualified-etf", ProtoInstrumentType.INSTRUMENT_TYPE_ETF),
        )
        instruments.shares = mapOf("qualified-share" to Share.newBuilder().setForQualInvestorFlag(true).build())
        instruments.etfs = mapOf("qualified-etf" to ru.tinkoff.piapi.contract.v1.Etf.newBuilder()
            .setForQualInvestorFlag(true).setFocusType("fixed_income").build())

        broker.instrument(InstrumentUid("qualified-share"))!!.qualifiedOnly shouldBe true
        broker.instrument(InstrumentUid("qualified-etf"))!!.let {
            it.qualifiedOnly shouldBe true
            it.fundFocus shouldBe "fixed_income"
        }
    }

    @Test
    fun `ticker lookup selects exact match by board preference and resolves full instrument`() {
        instruments.instruments = listOf("sber-tqtf" to "TQTF", "sber-tqbr" to "TQBR").associate { (uid, board) ->
            uid to baseInstrument(uid, ProtoInstrumentType.INSTRUMENT_TYPE_SHARE).toBuilder()
                .setTicker("SBER").setClassCode(board).build()
        }
        instruments.shares = instruments.instruments.keys.associateWith { Share.getDefaultInstance() }
        instruments.searchResults = listOf(
            ru.tinkoff.piapi.contract.v1.InstrumentShort.newBuilder().setUid("sber-tqtf").setTicker("SBER").setClassCode("TQTF").build(),
            ru.tinkoff.piapi.contract.v1.InstrumentShort.newBuilder().setUid("sber-tqbr").setTicker("SBER").setClassCode("TQBR").build(),
        )

        val found = broker.findInstrument("sber")!!
        found.uid shouldBe InstrumentUid("sber-tqbr")
        found.ticker shouldBe "SBER"
        found.classCode shouldBe "TQBR"
        instruments.findRequests.single().query shouldBe "sber"
        broker.findInstrument("NOPE") shouldBe null
        broker.watchInstrument("SBER", null) shouldBe null
        broker.watchInstrument("SBER", "TQTF")?.uid shouldBe InstrumentUid("sber-tqtf")
    }

    @Test
    fun `last price returns instrument uid price and timestamp`() {
        val uid = InstrumentUid("bond-uid")
        val time = timestamp("2026-11-09T10:15:00Z")
        marketData.prices = listOf(ru.tinkoff.piapi.contract.v1.LastPrice.newBuilder()
            .setInstrumentUid(uid.value).setPrice(quotation("98.5")).setTime(time).build())

        broker.lastPrice(uid) shouldBe ru.enzolu.invest.domain.port.LastPrice(uid, BigDecimal("98.500000000"), Instant.parse("2026-11-09T10:15:00Z"))
        marketData.requests.single().instrumentIdList shouldBe listOf(uid.value)
    }
}
