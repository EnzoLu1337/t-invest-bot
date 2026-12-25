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

    @Test
    fun `web reports reject requests without valid Telegram init data`() {
        controller.income(null, null, null).statusCode.value() shouldBe 401
        controller.evaluation("bad", null).statusCode.value() shouldBe 401
        controller.status("bad").statusCode.value() shouldBe 401
    }

    @Test
    fun `web income accepts bounded ISO date range and returns sanitized contract`() {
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
