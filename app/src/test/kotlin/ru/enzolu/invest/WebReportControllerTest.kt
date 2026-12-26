package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import ru.enzolu.invest.analytics.portfolio.FinancialHistory
import ru.enzolu.invest.analytics.portfolio.InstrumentActions
import ru.enzolu.invest.digest.analysis.IncomeAccount
import ru.enzolu.invest.digest.analysis.IncomeView
import ru.enzolu.invest.domain.instrument.InstrumentUid
import ru.enzolu.invest.domain.money.CurrencyCode
import ru.enzolu.invest.domain.money.Money
import ru.enzolu.invest.domain.operation.Operation
import ru.enzolu.invest.domain.operation.OperationState
import ru.enzolu.invest.domain.operation.OperationType
import ru.enzolu.invest.domain.portfolio.PortfolioSnapshot
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebEvaluationResponse
import ru.enzolu.invest.config.WebEvaluationSource
import ru.enzolu.invest.config.WebIncomeResponse
import ru.enzolu.invest.config.toWeb
import ru.enzolu.invest.config.WebIncomeSource
import ru.enzolu.invest.config.WebIncomeAccount
import ru.enzolu.invest.config.WebIncomeSecurity
import ru.enzolu.invest.config.WebIncomePeriod
import ru.enzolu.invest.config.WebReportController
import ru.enzolu.invest.config.WebShadowExecution
import ru.enzolu.invest.telegram.web.TelegramWebAppAuth

class WebReportControllerTest {
    private val now = Instant.parse("2026-12-20T12:00:00Z")
    private val auth = TelegramWebAppAuth("123:token", 42, Clock.fixed(now, ZoneOffset.UTC))
    private val controller = WebReportController(
        auth,
        WebIncomeSource { _, _ -> WebIncomeResponse("2026-01-01", "2026-12-20", emptyList()) },
        WebEvaluationSource { WebEvaluationResponse("2026-01-01", "2026-12-20", 0, 0, 0, 0, 0, null, null, 0, 0, WebShadowExecution(0, 0, 0, 0, 0, 0, null, null)) },
        Clock.fixed(now, ZoneOffset.UTC),
    )

    private fun sampleIncome(account: String?, status: String?): WebIncomeResponse {
        val full = WebIncomeSecurity("ASSET1", "First", "SHARE", "RUB", "1", "1", "2", "0", "1", "1", null)
        val partial = full.copy(ticker = "ASSET2", total = null, gap = "HISTORY")
        val item = WebIncomeAccount("Main", null, null, false, emptyList(), securities = listOf(full, partial))
        val data = WebIncomeResponse("2026-01-01", "2026-12-20", listOf(item, item.copy(name = "Main 2")))
        val reports = WebReportController(auth, WebIncomeSource { _, _ -> data }, WebEvaluationSource { error("unused") },
            Clock.fixed(now, ZoneOffset.UTC))
        return reports.income(signedInitData(), null, null, view = "securities", account = account, status = status).body as WebIncomeResponse
    }

    @Test
    fun `account selection uses exact names before pagination`() {
        val names = sampleIncome("Main", null).accounts.map { it.name }
        names shouldBe listOf("Main")
    }

    @Test
    fun `complete rows can belong to a partial account`() {
        val selected = sampleIncome("Main 2", "complete").rows.map { it.ticker }
        selected shouldBe listOf("ASSET1")
    }

    @Test
    fun `legacy duplicate labels and removed accounts do not select even one row or day`() {
        val account = WebIncomeAccount("Main", null, null, false, emptyList())
        val day = WebIncomePeriod("Main", "2026-04-04", "2026-04-04", "day", true, null, emptyList())
        val reports = WebReportController(auth, WebIncomeSource { _, _ ->
            WebIncomeResponse(day.from, day.through, listOf(account, account), periods = listOf(day))
        }, WebEvaluationSource { error("unused") }, Clock.fixed(now, ZoneOffset.UTC))
        for (requested in listOf("Main", "Removed")) {
            val result = reports.income(signedInitData(), null, null, view = "days", account = requested).body as WebIncomeResponse
            result.accounts shouldBe emptyList()
            result.periods shouldBe emptyList()
        }
    }

    @Test
    fun `unconfirmed totals are never promoted to a full selected range`() {
        val day = LocalDate.parse("2026-12-19")
        val at = Instant.parse("2026-12-19T13:00:00Z")
        val cash = Money.of("100", CurrencyCode.RUB)
        val snapshot = PortfolioSnapshot(1, day, at, cash, cash, emptyList(), operationsSynced = true)
        val margin = Operation("synthetic", 1, null, at, OperationType.OTHER, "OPERATION_TYPE_ACCRUING_VARMARGIN",
            OperationState.EXECUTED, null, null, null, cash)
        val history = FinancialHistory(snapshot, emptyList(), listOf(margin), emptyMap(), InstrumentActions(emptyList()),
            emptyMap(), emptySet())
        val view = IncomeView(day, day.plusDays(1), listOf(IncomeAccount("A", at, history, emptyMap()))).toWeb()
        val account = view.accounts.single()
        account.complete shouldBe false
        account.currencies.single().total shouldBe null
        account.currencies.single().knownSubtotal shouldBe cash.amount.toPlainString()
        view.periods.single { it.granularity == "month" }.complete shouldBe false
        view.periods.single { it.granularity == "day" && it.from == day.toString() }.complete shouldBe true
    }

    @Test
    fun `opaque account selection preserves choices and filters rows and periods independently before paging`() {
        val row = WebIncomeSecurity("ABC", "Stock", "SHARE", "RUB", "1", "3", "4", "0", "1", "1", null)
        val rows = (1..26).map { row.copy(ticker = "ABC$it", accountRef = "inc-B") } +
            listOf(row.copy(ticker = "GAP", total = null, accountRef = "inc-B"),
                row.copy(ticker = "UNRELIABLE", gap = "HISTORY", accountRef = "inc-B"))
        val a = WebIncomeAccount("Main", null, null, true, emptyList(), securities = listOf(row), accountRef = "inc-A")
        val b = a.copy(complete = false, securities = rows, accountRef = "inc-B")
        val day = WebIncomePeriod("Main", "2026-04-04", "2026-04-04", "day", true, null, emptyList(), accountRef = "inc-B")
        val reports = WebReportController(auth, WebIncomeSource { _, _ ->
            WebIncomeResponse(day.from, day.through, listOf(a, b), periods = listOf(day, day.copy(complete = false),
                day.copy(accountRef = "inc-A")))
        }, WebEvaluationSource { error("unused") }, Clock.fixed(now, ZoneOffset.UTC))
        fun select(view: String, status: String, page: String = "1", ref: String = "inc-B") =
            reports.income(signedInitData(), null, null, view, page, ref, status = status).body as WebIncomeResponse
        val noBonds = reports.income(signedInitData(), null, null, view = "securities",
            account = "inc-B", assetClass = "BOND").body as WebIncomeResponse
        noBonds.rows shouldBe emptyList()
        val second = select("securities", "complete", "2")
        second.accountChoices.map { it.ref } shouldBe listOf("inc-A", "inc-B")
        second.accounts.single().complete shouldBe false
        second.pages shouldBe 2
        second.rows.single().ticker shouldBe "ABC26"
        select("securities", "incomplete").rows.map { it.ticker } shouldBe listOf("GAP", "UNRELIABLE")
        select("winners", "incomplete").rows shouldBe emptyList()
        select("days", "complete").periods shouldBe listOf(day)
        select("summary", "complete").accounts shouldBe emptyList()
        val missing = select("days", "all", ref = "inc-GONE")
        missing.accountChoices.size shouldBe 2
        missing.periods shouldBe emptyList()
    }

    @Test
    fun `web exposes verified alternatives and safe movement details without changing requested dates`() {
        val day = LocalDate.parse("2026-12-19")
        val at = Instant.parse("2026-12-19T13:00:00Z")
        val cash = Money.of("100", CurrencyCode.RUB)
        val snapshot = PortfolioSnapshot(1, day, at, cash, cash, emptyList(), operationsSynced = true)
        val prior = snapshot.copy(tradingDate = day.minusDays(1), takenAt = at.minusSeconds(86400))
        val unknown = Operation("synthetic", 1, null, at.minusSeconds(100000), OperationType.OTHER,
            "PRIVATE_RAW", OperationState.EXECUTED, null, null, null, Money.zero(CurrencyCode.RUB))
        val history = FinancialHistory(snapshot, listOf(prior), listOf(unknown), emptyMap(), InstrumentActions(emptyList()),
            emptyMap(), emptySet())
        val view = IncomeView(day.minusDays(2), day,
            listOf(IncomeAccount("A", at, history, emptyMap(), accountRef = "inc-A"))).toWeb()
        val account = view.accounts.single()
        view.from shouldBe day.minusDays(2).toString()
        account.complete shouldBe false
        account.suggested?.from shouldBe day
        account.suggested?.through shouldBe day
        val gap = account.gaps.single { "неизвестного типа" in it.reason }
        gap.date shouldBe day.minusDays(1)
        gap.measure.isNotBlank() shouldBe true
        gap.action.isNotBlank() shouldBe true
        view.toString().contains("PRIVATE_RAW") shouldBe false
        view.periods.all { it.accountRef == account.accountRef } shouldBe true
    }

    @Test
    fun `an unsynced empty ledger does not report observed zero payments`() {
        val day = LocalDate.parse("2026-12-19")
        val at = Instant.parse("2026-12-19T13:00:00Z")
        val cash = Money.of("100", CurrencyCode.RUB)
        val snapshot = PortfolioSnapshot(1, day, at, cash, cash, emptyList(), operationsSynced = false)
        val history = FinancialHistory(snapshot, emptyList(), emptyList(), emptyMap(), InstrumentActions(emptyList()),
            emptyMap(), emptySet())
        val account = IncomeView(day, day, listOf(IncomeAccount("A", at, history, emptyMap()))).toWeb().accounts.single()
        val currency = account.currencies.single()
        currency.total shouldBe null
        currency.knownSubtotal shouldBe null
        listOf(currency.dividends, currency.coupons, currency.taxes, currency.fees).filterNotNull() shouldBe emptyList()
        account.suggested shouldBe null
    }

    @Test
    fun `web reports reject requests without valid Telegram init data`() {
        controller.income(null, null, null).statusCode.value() shouldBe 401
        controller.evaluation("bad", null).statusCode.value() shouldBe 401
        controller.status("bad").statusCode.value() shouldBe 401
    }

    @Test
    fun `web income accepts bounded ISO date range and returns sanitized contract`() {
        controller.income(signedInitData(), "2026-01-01", "2026-12-21").statusCode.value() shouldBe 400
        controller.income(signedInitData(), "1969-12-31", "2026-12-20").statusCode.value() shouldBe 400
        val response = controller.income(signedInitData(), "2026-01-01", "2026-12-20")
        response.statusCode.value() shouldBe 200
        response.body shouldBe WebIncomeResponse("2026-01-01", "2026-12-20", emptyList())
    }

    @Test
    fun `web evaluation rejects invalid days without invoking the source`() {
        controller.evaluation(signedInitData(), "0").statusCode.value() shouldBe 400
        controller.evaluation(signedInitData(), "not-a-number").statusCode.value() shouldBe 400
    }

    @Test
    fun `income payout views expose matching security cash rows`() {
        val source = WebIncomeSource { _, _ ->
            WebIncomeResponse(
                "2026-01-01", "2026-12-20", listOf(
                    WebIncomeAccount(
                        name = "A1", takenAt = "2026-12-20T08:00:00Z", availableThrough = "2026-12-20",
                        complete = true, currencies = emptyList(), securities = listOf(
                            WebIncomeSecurity(
                                ticker = "SBER", name = "Sber", assetClass = "SHARE", currency = "RUB",
                                quantity = "1", opening = "1", closing = "2", realized = "0", unrealized = "1", total = "1", gap = null,
                                dividends = "10", coupons = "0", taxes = "-1", fees = "0",
                            ),
                        ),
                    ),
                ),
            )
        }
        val reports = WebReportController(auth, source, WebEvaluationSource { WebEvaluationResponse("2026-01-01", "2026-12-20", 0, 0, 0, 0, 0, null, null, 0, 0, WebShadowExecution(0, 0, 0, 0, 0, 0, null, null)) }, Clock.fixed(now, ZoneOffset.UTC))

        val response = reports.income(signedInitData(), null, null, view = "dividends")

        response.statusCode.value() shouldBe 200
        (response.body as WebIncomeResponse).rows.size shouldBe 1
    }

    @Test
    fun `income day view exposes daily period rows`() {
        val source = WebIncomeSource { _, _ ->
            WebIncomeResponse(
                "2026-12-19", "2026-12-20", emptyList(),
                periods = listOf(
                    WebIncomePeriod("A1", "2026-12-19", "2026-12-19", "day", true, null, emptyList()),
                    WebIncomePeriod("A1", "2026-12-01", "2026-12-19", "month", true, null, emptyList()),
                ),
            )
        }
        val reports = WebReportController(auth, source, WebEvaluationSource { WebEvaluationResponse("2026-01-01", "2026-12-20", 0, 0, 0, 0, 0, null, null, 0, 0, WebShadowExecution(0, 0, 0, 0, 0, 0, null, null)) }, Clock.fixed(now, ZoneOffset.UTC))

        val response = reports.income(signedInitData(), null, null, view = "days")

        response.statusCode.value() shouldBe 200
        (response.body as WebIncomeResponse).periods.map { it.granularity } shouldBe listOf("day")

        val filtered = reports.income(signedInitData(), null, null, view = "days", account = "A2")
        (filtered.body as WebIncomeResponse).periods shouldBe emptyList()
    }

    private fun signedInitData(): String {
        val values = linkedMapOf("auth_date" to now.epochSecond.toString(), "query_id" to "test", "user" to "{\"id\":42}")
        val check = values.toSortedMap().entries.joinToString("\n") { (key, value) -> "$key=$value" }
        val secret = hmac("WebAppData", "123:token".toByteArray(StandardCharsets.UTF_8))
        val hash = hmacBytes(secret, check.toByteArray(StandardCharsets.UTF_8)).toHex()
        return values.entries.joinToString("&") { (key, value) ->
            "$key=${URLEncoder.encode(value, StandardCharsets.UTF_8)}"
        } + "&hash=$hash"
    }

    private fun hmac(key: String, value: ByteArray) = hmacBytes(key.toByteArray(StandardCharsets.UTF_8), value)

    private fun hmacBytes(key: ByteArray, value: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, algorithm))
        doFinal(value)
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    @Test
    fun `missing security total prevents both account and period completion`() {
        val day = LocalDate.parse("2026-12-19")
        val at = Instant.parse("2026-12-19T13:00:00Z")
        val cash = Money.of("100", CurrencyCode.RUB)
        val snapshot = PortfolioSnapshot(1, day, at, cash, cash, emptyList(), operationsSynced = true)
        val buy = Operation("synthetic", 1, null, at, OperationType.BUY, "OPERATION_TYPE_BUY",
            OperationState.EXECUTED, InstrumentUid("missing"), 1.toBigDecimal(), null, -cash)
        val history = FinancialHistory(snapshot, emptyList(), listOf(buy), emptyMap(), InstrumentActions(emptyList()),
            emptyMap(), emptySet())
        val view = IncomeView(day, day, listOf(IncomeAccount("A", at, history, emptyMap())))
        val data = view.toWeb()
        val truncated = view.copy(through = day.plusDays(1)).toWeb().accounts.single()
        requireNotNull(truncated.warning).contains("устарел") shouldBe true
        truncated.warning.contains(requireNotNull(data.accounts.single().warning)) shouldBe true
        data.accounts.single().complete shouldBe false
        data.accounts.single().currencies.single().realizedPartial shouldBe true
        data.accounts.single().currencies.single().total shouldBe null
        data.periods.map { it.complete } shouldBe listOf(false, false)
        val margin = buy.copy(type = OperationType.OTHER, rawType = "OPERATION_TYPE_ACCRUING_VARMARGIN",
            instrumentUid = null, quantity = null, amount = cash)
        val cashOnly = FinancialHistory(snapshot, emptyList(), listOf(margin), emptyMap(), InstrumentActions(emptyList()),
            emptyMap(), emptySet())
        val full = view.copy(accounts = listOf(view.accounts.single().copy(history = cashOnly))).toWeb()
        val currency = full.accounts.single().currencies.single()
        currency.total shouldBe cash.amount.toPlainString()
        currency.variationMargin shouldBe currency.total
        currency.snapshotResult shouldBe null
        full.periods.all { it.complete } shouldBe true
    }
}
